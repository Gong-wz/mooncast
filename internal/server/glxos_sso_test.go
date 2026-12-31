package server

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"net/url"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"golang.org/x/crypto/bcrypt"

	"mooncast/internal/database"
)

func newTestAuth(t *testing.T) (*Auth, *database.DB) {
	t.Helper()
	db, err := database.Open(filepath.Join(t.TempDir(), "test.db"))
	if err != nil {
		t.Fatalf("open db: %v", err)
	}
	t.Cleanup(func() { _ = db.Close() })
	return NewAuth(db), db
}

func setGLXOSSSOHeaders(r *http.Request, secret, userID, username, role string, ts int64, nickname string) {
	tsStr := strconv.FormatInt(ts, 10)
	r.Header.Set(glxosSSOHeaderUserID, userID)
	r.Header.Set(glxosSSOHeaderUsername, username)
	r.Header.Set(glxosSSOHeaderRole, role)
	r.Header.Set(glxosSSOHeaderTs, tsStr)
	if nickname != "" {
		r.Header.Set(glxosSSOHeaderNickname, nickname)
	}
	r.Header.Set(glxosSSOHeaderSig, computeGLXOSSSOSig(secret, userID, username, role, tsStr))
}

func TestGLXOSSSO_AutoCreateAdminAndUser(t *testing.T) {
	secret := "test-sso-secret-admin-user"
	t.Setenv("GLXOS_SSO_SECRET", secret)
	auth, db := newTestAuth(t)
	ctx := context.Background()
	now := time.Now()

	reqAdmin := httptest.NewRequest(http.MethodGet, "/api/v1/auth/me", nil)
	setGLXOSSSOHeaders(reqAdmin, secret, "1", "admin", "admin", now.Unix(), url.QueryEscape("超级管理员"))
	claims, glxUID, managed, disabled, err := auth.ResolveGLXOSSSO(ctx, reqAdmin, now)
	if err != nil || !managed || disabled || claims == nil {
		t.Fatalf("admin sso: err=%v managed=%v disabled=%v claims=%v", err, managed, disabled, claims)
	}
	if glxUID != "1" || claims.Username != "admin" || claims.Role != "admin" || claims.DisplayName != "超级管理员" {
		t.Fatalf("admin claims mismatch: %+v glx=%s", claims, glxUID)
	}
	u, _ := db.GetUserByUsername(ctx, "admin")
	if u == nil || u.Role != "admin" {
		t.Fatalf("admin user not persisted: %+v", u)
	}

	reqUser := httptest.NewRequest(http.MethodGet, "/api/v1/auth/me", nil)
	setGLXOSSSOHeaders(reqUser, secret, "2", "101", "user", now.Unix(), "")
	claims2, glx2, managed2, disabled2, err := auth.ResolveGLXOSSSO(ctx, reqUser, now)
	if err != nil || !managed2 || disabled2 || claims2 == nil {
		t.Fatalf("user sso: err=%v managed=%v disabled=%v claims=%v", err, managed2, disabled2, claims2)
	}
	if glx2 != "2" || claims2.Username != "101" || claims2.Role != "user" || claims2.DisplayName != "101" {
		t.Fatalf("user claims mismatch: %+v", claims2)
	}
}

func TestGLXOSSSO_RejectForgedAndExpired(t *testing.T) {
	secret := "test-sso-secret-forged"
	t.Setenv("GLXOS_SSO_SECRET", secret)
	auth, _ := newTestAuth(t)
	now := time.Now()

	forged := httptest.NewRequest(http.MethodGet, "/", nil)
	setGLXOSSSOHeaders(forged, secret, "3", "alice", "user", now.Unix(), "")
	forged.Header.Set(glxosSSOHeaderSig, "deadbeef")
	if claims, _, managed, disabled, err := auth.ResolveGLXOSSSO(context.Background(), forged, now); err != nil || managed || disabled || claims != nil {
		t.Fatalf("forged signature should be rejected, got managed=%v disabled=%v claims=%v err=%v", managed, disabled, claims, err)
	}

	expired := httptest.NewRequest(http.MethodGet, "/", nil)
	setGLXOSSSOHeaders(expired, secret, "4", "bob", "user", now.Add(-10*time.Minute).Unix(), "")
	if claims, _, managed, disabled, err := auth.ResolveGLXOSSSO(context.Background(), expired, now); err != nil || managed || disabled || claims != nil {
		t.Fatalf("expired timestamp should be rejected, got managed=%v disabled=%v claims=%v err=%v", managed, disabled, claims, err)
	}
}

func TestGLXOSSSO_SyncNicknameRoleAndNormalize(t *testing.T) {
	secret := "test-sso-secret-sync"
	t.Setenv("GLXOS_SSO_SECRET", secret)
	auth, db := newTestAuth(t)
	ctx := context.Background()
	now := time.Now()

	req1 := httptest.NewRequest(http.MethodGet, "/", nil)
	setGLXOSSSOHeaders(req1, secret, "5", "carol", "user", now.Unix(), url.QueryEscape("旧昵称"))
	if _, _, _, _, err := auth.ResolveGLXOSSSO(ctx, req1, now); err != nil {
		t.Fatalf("create: %v", err)
	}

	req2 := httptest.NewRequest(http.MethodGet, "/", nil)
	setGLXOSSSOHeaders(req2, secret, "5", "carol", "admin", now.Unix(), url.QueryEscape("新昵称"))
	claims, _, managed, disabled, err := auth.ResolveGLXOSSSO(ctx, req2, now)
	if err != nil || !managed || disabled || claims == nil || claims.DisplayName != "新昵称" || claims.Role != "admin" {
		t.Fatalf("sync mismatch: err=%v managed=%v disabled=%v claims=%+v", err, managed, disabled, claims)
	}

	badName := httptest.NewRequest(http.MethodGet, "/", nil)
	setGLXOSSSOHeaders(badName, secret, "9", "bad name!", "user", now.Unix(), "")
	claimsBad, _, managedBad, disabledBad, err := auth.ResolveGLXOSSSO(ctx, badName, now)
	if err != nil || !managedBad || disabledBad || claimsBad == nil || claimsBad.Username != "glx_9" {
		t.Fatalf("normalize failed: err=%v managed=%v disabled=%v claims=%+v", err, managedBad, disabledBad, claimsBad)
	}
	if u, _ := db.GetUserByUsername(ctx, "glx_9"); u == nil {
		t.Fatal("normalized user missing")
	}
}

func TestGLXOSSSO_ConcurrentFirstLogin(t *testing.T) {
	secret := "test-sso-secret-concurrent"
	t.Setenv("GLXOS_SSO_SECRET", secret)
	auth, db := newTestAuth(t)
	now := time.Now()

	const n = 16
	var wg sync.WaitGroup
	var okCount, errCount atomic.Int32
	wg.Add(n)
	for i := 0; i < n; i++ {
		go func() {
			defer wg.Done()
			req := httptest.NewRequest(http.MethodGet, "/", nil)
			setGLXOSSSOHeaders(req, secret, "88", "concurrent_user", "user", now.Unix(), "并发")
			claims, _, managed, disabled, err := auth.ResolveGLXOSSSO(context.Background(), req, now)
			if err != nil {
				errCount.Add(1)
				return
			}
			if managed && !disabled && claims != nil && claims.Username == "concurrent_user" {
				okCount.Add(1)
			}
		}()
	}
	wg.Wait()
	if errCount.Load() != 0 || okCount.Load() != n {
		t.Fatalf("concurrent login err=%d ok=%d", errCount.Load(), okCount.Load())
	}
	if count, err := db.CountUsers(context.Background()); err != nil || count != 1 {
		t.Fatalf("expected 1 user, got count=%d err=%v", count, err)
	}
}

func TestOptionalAuth_SSOOverridesJWTCookieAndMeFlag(t *testing.T) {
	secret := "test-sso-secret-override"
	t.Setenv("GLXOS_SSO_SECRET", secret)
	auth, db := newTestAuth(t)
	h := &Handler{db: db, auth: auth}
	ctx := context.Background()
	now := time.Now()

	hash, _ := randomUnusablePasswordHash()
	native := &database.User{Username: "native", DisplayName: "Native", PasswordHash: hash, Role: "user"}
	if _, err := db.CreateUser(ctx, native); err != nil {
		t.Fatalf("create native: %v", err)
	}
	tok, err := auth.IssueToken(ctx, native)
	if err != nil {
		t.Fatalf("issue token: %v", err)
	}

	req := httptest.NewRequest(http.MethodGet, "/api/v1/auth/me", nil)
	req.AddCookie(&http.Cookie{Name: authCookieName, Value: tok})
	setGLXOSSSOHeaders(req, secret, "42", "glx_admin", "admin", now.Unix(), "GLX")
	rr := httptest.NewRecorder()
	auth.OptionalAuth(http.HandlerFunc(h.me)).ServeHTTP(rr, req)
	if rr.Code != http.StatusOK {
		t.Fatalf("me status=%d body=%s", rr.Code, rr.Body.String())
	}
	var env struct {
		Data map[string]any `json:"data"`
	}
	if err := json.Unmarshal(rr.Body.Bytes(), &env); err != nil {
		t.Fatalf("decode me: %v", err)
	}
	if env.Data["username"] != "glx_admin" || env.Data["role"] != "admin" || env.Data["sso_managed"] != true || env.Data["allow_register"] != false {
		t.Fatalf("me SSO mismatch: %+v", env.Data)
	}
}

func TestGLXOSSSO_DisabledUserCannotBypassViaCookieOrLocalAuth(t *testing.T) {
	secret := "test-sso-disabled-hardening"
	t.Setenv("GLXOS_SSO_SECRET", secret)
	auth, db := newTestAuth(t)
	h := NewRouter(&Handler{db: db, auth: auth})
	ctx := context.Background()

	hash, _ := randomUnusablePasswordHash()
	native := &database.User{Username: "native_valid", DisplayName: "Native", PasswordHash: hash, Role: "user"}
	if _, err := db.CreateUser(ctx, native); err != nil {
		t.Fatalf("create native: %v", err)
	}
	tok, err := auth.IssueToken(ctx, native)
	if err != nil {
		t.Fatalf("issue token: %v", err)
	}
	disabledUser := &database.User{Username: "disabled_alice", DisplayName: "Alice", PasswordHash: hash, Role: "user", Disabled: true}
	if _, err := db.CreateUser(ctx, disabledUser); err != nil {
		t.Fatalf("create disabled user: %v", err)
	}

	// 1. Disabled SSO user carrying a valid native JWT cookie must NOT fall back to native cookie
	meReq := httptest.NewRequest(http.MethodGet, "/api/v1/auth/me", nil)
	meReq.AddCookie(&http.Cookie{Name: authCookieName, Value: tok})
	setGLXOSSSOHeaders(meReq, secret, "10", "disabled_alice", "user", time.Now().Unix(), "Alice")
	rr := httptest.NewRecorder()
	h.ServeHTTP(rr, meReq)
	if rr.Code != http.StatusOK {
		t.Fatalf("/me status=%d body=%s", rr.Code, rr.Body.String())
	}
	var env struct {
		Data map[string]any `json:"data"`
	}
	if err := json.Unmarshal(rr.Body.Bytes(), &env); err != nil {
		t.Fatalf("decode me: %v", err)
	}
	if env.Data["authenticated"] != false || env.Data["sso_managed"] != true || env.Data["allow_register"] != false {
		t.Fatalf("disabled SSO /me must keep sso_managed=true and block auth/register: %+v", env.Data)
	}

	// 2. Disabled SSO user must receive 403 account_disabled on guest & user routes (even with require_login=0)
	for _, ep := range []string{"/api/v1/public/stats", "/api/v1/library", "/api/v1/settings"} {
		req := httptest.NewRequest(http.MethodGet, ep, nil)
		req.AddCookie(&http.Cookie{Name: authCookieName, Value: tok})
		setGLXOSSSOHeaders(req, secret, "10", "disabled_alice", "admin", time.Now().Unix(), "Alice")
		rr := httptest.NewRecorder()
		h.ServeHTTP(rr, req)
		if rr.Code != http.StatusForbidden || !strings.Contains(rr.Body.String(), "account_disabled") {
			t.Fatalf("%s expected 403 account_disabled, got %d body=%s", ep, rr.Code, rr.Body.String())
		}
	}

	// 3. Local login and register endpoints are disabled under GLXOS_SSO_SECRET
	for _, ep := range []string{"/api/v1/auth/login", "/api/v1/auth/register"} {
		req := httptest.NewRequest(http.MethodPost, ep, strings.NewReader(`{"username":"hack","password":"password123"}`))
		req.Header.Set("Content-Type", "application/json")
		rr := httptest.NewRecorder()
		h.ServeHTTP(rr, req)
		if rr.Code != http.StatusForbidden || !strings.Contains(rr.Body.String(), "glxos_managed") {
			t.Fatalf("%s expected 403 glxos_managed, got %d body=%s", ep, rr.Code, rr.Body.String())
		}
	}
}

func TestGLXOSSSO_EnableRequireLoginDoesNotForceRelogin(t *testing.T) {
	secret := "test-sso-require-login"
	t.Setenv("GLXOS_SSO_SECRET", secret)
	auth, db := newTestAuth(t)
	h := NewRouter(&Handler{db: db, auth: auth})

	req := httptest.NewRequest(http.MethodPut, "/api/v1/settings", strings.NewReader(`{"require_login":true}`))
	req.Header.Set("Content-Type", "application/json")
	setGLXOSSSOHeaders(req, secret, "1", "admin", "admin", time.Now().Unix(), "Admin")
	rr := httptest.NewRecorder()
	h.ServeHTTP(rr, req)
	if rr.Code != http.StatusOK {
		t.Fatalf("updateSettings status=%d body=%s", rr.Code, rr.Body.String())
	}
	var env struct {
		Data struct {
			OK              bool `json:"ok"`
			ReloginRequired bool `json:"relogin_required"`
		} `json:"data"`
	}
	if err := json.Unmarshal(rr.Body.Bytes(), &env); err != nil {
		t.Fatalf("decode settings resp: %v", err)
	}
	if !env.Data.OK || env.Data.ReloginRequired {
		t.Fatalf("SSO admin enabling require_login must not return relogin_required=true: %+v", env.Data)
	}
}

func TestApplySystemUpdateBlockedUnderGLXOSManaged(t *testing.T) {
	secret := "test-sso-block-self-update"
	t.Setenv("GLXOS_SSO_SECRET", secret)
	auth, db := newTestAuth(t)
	h := NewRouter(&Handler{db: db, auth: auth})

	for _, ep := range []string{"/api/v1/settings/update/apply", "/api/v1/settings/update/jobs"} {
		req := httptest.NewRequest(http.MethodPost, ep, strings.NewReader(`{"target":"9.9.9"}`))
		req.Header.Set("Content-Type", "application/json")
		setGLXOSSSOHeaders(req, secret, "1", "admin", "admin", time.Now().Unix(), "Admin")
		rr := httptest.NewRecorder()
		h.ServeHTTP(rr, req)
		if rr.Code != http.StatusForbidden || !strings.Contains(rr.Body.String(), "glxos_managed") {
			t.Fatalf("%s expected 403 glxos_managed, got %d body=%s", ep, rr.Code, rr.Body.String())
		}
	}
}

func postGLXOSSyncUsers(secret, userID, username, role, body string) *http.Request {
	req := httptest.NewRequest(http.MethodPost, "/api/v1/internal/glxos/sync-users", strings.NewReader(body))
	req.Header.Set("Content-Type", "application/json")
	setGLXOSSSOHeaders(req, secret, userID, username, role, time.Now().Unix(), "")
	return req
}

func TestGLXOSSyncUsers_AuthAndIdempotentUpsert(t *testing.T) {
	secret := "test-sync-users"
	t.Setenv("GLXOS_SSO_SECRET", secret)
	auth, db := newTestAuth(t)
	h := NewRouter(&Handler{db: db, auth: auth})
	ctx := context.Background()

	payload := `{"users":[{"id":1,"username":"should_not_exist","nickname":"x","role":"admin","disabled":false}]}`
	for _, tc := range []struct {
		name string
		req  *http.Request
	}{
		{"non-admin", postGLXOSSyncUsers(secret, "2", "member", "user", payload)},
		{"forged", func() *http.Request {
			r := postGLXOSSyncUsers(secret, "1", "admin", "admin", payload)
			r.Header.Set(glxosSSOHeaderSig, "deadbeef")
			return r
		}()},
	} {
		rr := httptest.NewRecorder()
		h.ServeHTTP(rr, tc.req)
		if rr.Code != http.StatusForbidden {
			t.Fatalf("%s status=%d want 403", tc.name, rr.Code)
		}
	}

	hash, _ := bcrypt.GenerateFromPassword([]byte("keep-secret"), bcrypt.MinCost)
	keepID, err := db.CreateUser(ctx, &database.User{
		Username:     "sync_keep",
		DisplayName:  "旧名",
		PasswordHash: string(hash),
		Role:         "user",
	})
	if err != nil {
		t.Fatalf("seed user: %v", err)
	}
	if err := db.UpsertWatchHistory(ctx, &database.WatchHistoryItem{
		UserID:      keepID,
		MediaKey:    "share:keep",
		Title:       "旧片",
		PositionSec: 12,
		DurationSec: 100,
	}); err != nil {
		t.Fatalf("seed history: %v", err)
	}

	body := `{"users":[{"id":7,"username":"sync_keep","nickname":"新昵称","role":"admin","disabled":true},{"id":99,"username":"bad name!","nickname":"访客","role":"member","disabled":false}]}`
	rr := httptest.NewRecorder()
	h.ServeHTTP(rr, postGLXOSSyncUsers(secret, "1", "admin", "admin", body))
	if rr.Code != http.StatusOK {
		t.Fatalf("sync status=%d body=%s", rr.Code, rr.Body.String())
	}

	kept, err := db.GetUserByUsername(ctx, "sync_keep")
	if err != nil || kept == nil || kept.ID != keepID || kept.PasswordHash != string(hash) || kept.DisplayName != "新昵称" || kept.Role != "admin" || !kept.Disabled {
		t.Fatalf("existing user not synced in place: %+v err=%v", kept, err)
	}
	hist, err := db.ListWatchHistory(ctx, keepID, 10)
	if err != nil || len(hist) != 1 || hist[0].Title != "旧片" {
		t.Fatalf("history overwritten: %+v err=%v", hist, err)
	}
	if created, err := db.GetUserByUsername(ctx, "glx_99"); err != nil || created == nil || !strings.HasPrefix(created.PasswordHash, "$2") {
		t.Fatalf("normalized user mismatch: %+v err=%v", created, err)
	}
}
