package server

import (
	"bytes"
	"context"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"path/filepath"
	"testing"
	"time"

	"mooncast/internal/database"
)

func TestV170_SubscriptionIDORAndPathGuard(t *testing.T) {
	db, err := database.Open(filepath.Join(t.TempDir(), "test.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()

	ctx := context.Background()
	subID, err := db.UpsertSubscription(ctx, &database.TVSubscription{
		UserID:     1,
		TaskName:   "AdminShow",
		ShareURL:   "https://pan.quark.cn/s/admin123456",
		TargetPath: "/MoonCast_Library/u_1/TV/AdminShow",
		Enabled:    true,
	})
	if err != nil {
		t.Fatal(err)
	}

	// SQL 层兜底：user_id=2 尝试按 ID=subID 更新管理员追更，必须 0 影响
	_, err = db.UpsertSubscription(ctx, &database.TVSubscription{
		ID:         subID,
		UserID:     2,
		TaskName:   "Hijacked",
		ShareURL:   "https://pan.quark.cn/s/evil123456",
		TargetPath: "/MoonCast_Library/u_2/TV/Hijacked",
		Enabled:    true,
	})
	if err != nil {
		t.Fatal(err)
	}
	got, err := db.GetSubscription(ctx, subID)
	if err != nil || got == nil {
		t.Fatal("expected subscription to remain intact")
	}
	if got.UserID != 1 || got.TaskName != "AdminShow" {
		t.Fatalf("IDOR vulnerability: subscription mutated to user=%d name=%s", got.UserID, got.TaskName)
	}

	// 普通用户路径边界校验
	if _, err := sanitizeSubscriptionTargetPath("/私人备份/资料", 2, false, "Show"); err == nil {
		t.Fatal("expected non-personal target_path rejected for normal user")
	}
	if _, err := sanitizeSubscriptionTargetPath("/MoonCast_Library/u_2/../u_1/TV/Show", 2, false, "Show"); err == nil {
		t.Fatal("expected traversal path rejected")
	}
	okPath, err := sanitizeSubscriptionTargetPath("/MoonCast_Library/u_2/TV/MyShow", 2, false, "MyShow")
	if err != nil || okPath != "/MoonCast_Library/u_2/TV/MyShow" {
		t.Fatalf("expected valid personal path, got %q err=%v", okPath, err)
	}
	adminPath, err := sanitizeSubscriptionTargetPath("/Custom_Dir/Show", 1, true, "Show")
	if err != nil || adminPath != "/Custom_Dir/Show" {
		t.Fatalf("expected admin custom path allowed, got %q err=%v", adminPath, err)
	}
}

func TestV170_AccountLoginLockout(t *testing.T) {
	lim := newLoginRateLimiter()
	now := time.Now()
	for i := 0; i < accountMaxFailures-1; i++ {
		lim.RecordAccountFailure("Admin", now)
		if locked, _ := lim.IsAccountLocked("admin", now); locked {
			t.Fatalf("should not lock before %d failures", accountMaxFailures)
		}
	}
	lim.RecordAccountFailure("admin", now)
	if locked, _ := lim.IsAccountLocked("ADMIN", now); !locked {
		t.Fatal("expected account locked after threshold failures (case-insensitive)")
	}
	lim.RecordAccountSuccess("admin")
	if locked, _ := lim.IsAccountLocked("admin", now); locked {
		t.Fatal("expected account unlocked after success")
	}
}

func TestV170_TrustedProxiesEnv(t *testing.T) {
	t.Cleanup(func() {
		t.Setenv("TRUSTED_PROXIES", "")
		reloadTrustedProxiesFromEnv()
	})

	t.Setenv("TRUSTED_PROXIES", "none")
	reloadTrustedProxiesFromEnv()
	req := httptest.NewRequest(http.MethodGet, "/api/v1/health", nil)
	req.RemoteAddr = "127.0.0.1:12345"
	req.Header.Set("X-Forwarded-For", "8.8.8.8")
	if got := extractTrustedClientIP(req); got != "127.0.0.1" {
		t.Fatalf("TRUSTED_PROXIES=none must ignore XFF, got %s", got)
	}

	t.Setenv("TRUSTED_PROXIES", "127.0.0.1")
	reloadTrustedProxiesFromEnv()
	if got := extractTrustedClientIP(req); got != "8.8.8.8" {
		t.Fatalf("TRUSTED_PROXIES=127.0.0.1 should trust loopback XFF, got %s", got)
	}
	reqLAN := httptest.NewRequest(http.MethodGet, "/api/v1/health", nil)
	reqLAN.RemoteAddr = "192.168.1.99:5555"
	reqLAN.Header.Set("X-Forwarded-For", "1.2.3.4")
	if got := extractTrustedClientIP(reqLAN); got != "192.168.1.99" {
		t.Fatalf("unlisted LAN IP must not spoof XFF, got %s", got)
	}
}

func TestV170_TVQRStoreCapAndMaxBytesMiddleware(t *testing.T) {
	store := newTVQRStore()
	for i := 0; i < tvQRMaxSessions; i++ {
		if _, _, err := store.start(); err != nil {
			t.Fatalf("unexpected error at %d: %v", i, err)
		}
	}
	if _, _, err := store.start(); err == nil {
		t.Fatal("expected errTVQRStoreFull when exceeding tvQRMaxSessions")
	}

	var readErr error
	handler := maxRequestBodyMiddleware(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, readErr = io.ReadAll(r.Body)
		if readErr != nil {
			http.Error(w, "too large", http.StatusRequestEntityTooLarge)
			return
		}
		w.WriteHeader(http.StatusOK)
	}))
	bigBody := bytes.Repeat([]byte("a"), int(defaultMaxRequestBodyBytes)+128)
	req := httptest.NewRequest(http.MethodPost, "/api/v1/auth/login", bytes.NewReader(bigBody))
	rec := httptest.NewRecorder()
	handler.ServeHTTP(rec, req)
	if readErr == nil || rec.Code != http.StatusRequestEntityTooLarge {
		t.Fatalf("expected 413 for oversized body, code=%d err=%v", rec.Code, readErr)
	}
}

func TestV171_DoubanPosterHMACSignature_RequireLogin(t *testing.T) {
	kSmall := normalizeDoubanPosterSigKey("https://img9.doubanio.com/view/photo/s_ratio_poster/public/p123456.jpg")
	kLarge := normalizeDoubanPosterSigKey("https://img9.doubanio.com/view/photo/x_ratio_poster/public/p123456.jpg")
	if kSmall == "" || kSmall != kLarge {
		t.Fatalf("size variants must normalize identically: %q vs %q", kSmall, kLarge)
	}

	db := openACTestDB(t)
	if err := db.SetSetting(context.Background(), "require_login", "true"); err != nil {
		t.Fatalf("set require_login: %v", err)
	}
	h := newACTestHandler(db)
	router := NewRouter(h)

	rawPoster := "https://img9.doubanio.com/view/photo/s_ratio_poster/public/p123456.jpg"
	unsignedProxy := "/api/v1/douban/poster?u=" + url.QueryEscape(rawPoster)

	// 1. 开启强制登录时，匿名无签名请求必须返回 401
	recAnon := doACRequest(router, http.MethodGet, unsignedProxy, "", "", "")
	if recAnon.Code != http.StatusUnauthorized {
		t.Fatalf("expected 401 for unsigned anonymous poster request, got %d", recAnon.Code)
	}

	// 2. 服务端签名 URL 后，验证逻辑放行（含 TV 端把 s_ratio_poster 升级为 x_ratio_poster）
	signedProxy := h.signDoubanPosterProxyURL(context.Background(), unsignedProxy)
	parsed, err := url.Parse(signedProxy)
	if err != nil {
		t.Fatalf("parse signedProxy: %v", err)
	}
	exp := parsed.Query().Get("exp")
	sig := parsed.Query().Get("sig")
	if !h.verifyDoubanPosterSig(context.Background(), rawPoster, exp, sig) {
		t.Fatal("expected original s_ratio_poster signature to verify")
	}
	upgradedPoster := "https://img9.doubanio.com/view/photo/x_ratio_poster/public/p123456.jpg"
	if !h.verifyDoubanPosterSig(context.Background(), upgradedPoster, exp, sig) {
		t.Fatal("expected TV-upgraded x_ratio_poster signature to verify")
	}
	if h.verifyDoubanPosterSig(context.Background(), "https://evil.example.com/p.jpg", exp, sig) {
		t.Fatal("tampered host must fail signature verification")
	}
}
