package server

import (
	"context"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"io"
	"net/http"
	"net/url"
	"os"
	"strconv"
	"strings"
	"sync"
	"time"

	"golang.org/x/crypto/bcrypt"

	"mooncast/internal/database"
)

const (
	glxosSSOHeaderUserID   = "X-GLX-User-ID"
	glxosSSOHeaderUsername = "X-GLX-Username"
	glxosSSOHeaderNickname = "X-GLX-Nickname"
	glxosSSOHeaderRole     = "X-GLX-Role"
	glxosSSOHeaderTs       = "X-GLX-Ts"
	glxosSSOHeaderSig      = "X-GLX-Sig"

	glxosSSOMaxSkewSec = 300

	ctxSSOManagedKey  ctxKey = "mooncast_sso_managed"
	ctxSSODisabledKey ctxKey = "mooncast_sso_disabled"
	ctxGLXOSUserIDKey ctxKey = "mooncast_glxos_user_id"
)

var glxosSSOCreateMu sync.Mutex

func glxosSSOSecret() string {
	return strings.TrimSpace(os.Getenv("GLXOS_SSO_SECRET"))
}

func isPurePositiveIntString(s string) bool {
	if s == "" {
		return false
	}
	for _, c := range s {
		if c < '0' || c > '9' {
			return false
		}
	}
	if len(s) > 1 && s[0] == '0' {
		return false
	}
	n, err := strconv.ParseInt(s, 10, 64)
	return err == nil && n > 0
}

func normalizeGLXOSUsername(rawUsername, userID string) string {
	uname := strings.TrimSpace(rawUsername)
	if uname == "" || !reValidUsername.MatchString(uname) || len([]rune(uname)) > 24 {
		return "glx_" + userID
	}
	return uname
}

func decodeGLXOSNickname(raw, fallback string) string {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return fallback
	}
	decoded, err := url.QueryUnescape(raw)
	if err != nil {
		decoded = raw
	}
	decoded = strings.TrimSpace(decoded)
	if decoded == "" {
		return fallback
	}
	return decoded
}

func glxosRoleFromHeader(role string) string {
	if strings.EqualFold(strings.TrimSpace(role), "admin") {
		return "admin"
	}
	return "user"
}

func computeGLXOSSSOSig(secret, userID, username, role, ts string) string {
	mac := hmac.New(sha256.New, []byte(secret))
	_, _ = mac.Write([]byte(userID + "|" + username + "|" + role + "|" + ts))
	return hex.EncodeToString(mac.Sum(nil))
}

func verifyGLXOSSSOHeaders(r *http.Request, secret string, now time.Time) (userID, username, nickname, role string, ok bool) {
	if secret == "" {
		return "", "", "", "", false
	}
	userID = strings.TrimSpace(r.Header.Get(glxosSSOHeaderUserID))
	username = strings.TrimSpace(r.Header.Get(glxosSSOHeaderUsername))
	nickname = strings.TrimSpace(r.Header.Get(glxosSSOHeaderNickname))
	role = strings.TrimSpace(r.Header.Get(glxosSSOHeaderRole))
	ts := strings.TrimSpace(r.Header.Get(glxosSSOHeaderTs))
	sig := strings.ToLower(strings.TrimSpace(r.Header.Get(glxosSSOHeaderSig)))
	if !isPurePositiveIntString(userID) || username == "" || ts == "" || sig == "" {
		return "", "", "", "", false
	}
	if role != "admin" && role != "user" {
		return "", "", "", "", false
	}
	tsUnix, err := strconv.ParseInt(ts, 10, 64)
	if err != nil {
		return "", "", "", "", false
	}
	skew := now.Unix() - tsUnix
	if skew < 0 {
		skew = -skew
	}
	if skew > glxosSSOMaxSkewSec {
		return "", "", "", "", false
	}
	expected := computeGLXOSSSOSig(secret, userID, username, role, ts)
	if !hmac.Equal([]byte(expected), []byte(sig)) {
		return "", "", "", "", false
	}
	return userID, username, nickname, role, true
}

func randomUnusablePasswordHash() (string, error) {
	var buf [32]byte
	if _, err := rand.Read(buf[:]); err != nil {
		return "", err
	}
	hash, err := bcrypt.GenerateFromPassword(buf[:], bcrypt.DefaultCost)
	if err != nil {
		return "", err
	}
	return string(hash), nil
}

// ResolveGLXOSSSO authenticates a request via GLXOS HMAC trust headers.
// When GLXOS_SSO_SECRET is empty or headers fail verification, returns ssoManaged=false.
// When headers verify cleanly for a disabled user, returns ssoManaged=true, ssoDisabled=true
// so OptionalAuth refuses fallback to native JWT cookies.
func (a *Auth) ResolveGLXOSSSO(ctx context.Context, r *http.Request, now time.Time) (claims *UserClaims, glxosUserID string, ssoManaged bool, ssoDisabled bool, err error) {
	secret := glxosSSOSecret()
	userID, rawUsername, rawNickname, rawRole, ok := verifyGLXOSSSOHeaders(r, secret, now)
	if !ok {
		return nil, "", false, false, nil
	}

	uname := normalizeGLXOSUsername(rawUsername, userID)
	role := glxosRoleFromHeader(rawRole)
	displayName := decodeGLXOSNickname(rawNickname, uname)

	glxosSSOCreateMu.Lock()
	defer glxosSSOCreateMu.Unlock()

	u, err := a.db.GetUserByUsername(ctx, uname)
	if err != nil {
		return nil, "", false, false, err
	}
	if u == nil {
		hash, herr := randomUnusablePasswordHash()
		if herr != nil {
			return nil, "", false, false, herr
		}
		u = &database.User{
			Username:     uname,
			DisplayName:  displayName,
			PasswordHash: hash,
			Role:         role,
		}
		if _, cerr := a.db.CreateUser(ctx, u); cerr != nil {
			existing, gerr := a.db.GetUserByUsername(ctx, uname)
			if gerr != nil {
				return nil, "", false, false, gerr
			}
			if existing == nil {
				return nil, "", false, false, cerr
			}
			u = existing
		}
	}

	if u.Disabled {
		return nil, userID, true, true, nil
	}

	changed := false
	if u.DisplayName != displayName {
		u.DisplayName = displayName
		changed = true
	}
	if u.Role != role {
		u.Role = role
		changed = true
	}
	if changed {
		if err := a.db.UpdateUser(ctx, u); err != nil {
			return nil, "", false, false, err
		}
	}

	return &UserClaims{
		UserID:      u.ID,
		Username:    u.Username,
		DisplayName: u.DisplayName,
		Role:        u.Role,
	}, userID, true, false, nil
}

func GetSSOManaged(ctx context.Context) bool {
	v, _ := ctx.Value(ctxSSOManagedKey).(bool)
	return v
}

func GetSSODisabled(ctx context.Context) bool {
	v, _ := ctx.Value(ctxSSODisabledKey).(bool)
	return v
}

func GetGLXOSUserID(ctx context.Context) string {
	v, _ := ctx.Value(ctxGLXOSUserIDKey).(string)
	return v
}

type glxosSyncUserPayload struct {
	ID       int64  `json:"id"`
	Username string `json:"username"`
	Nickname string `json:"nickname"`
	Role     string `json:"role"`
	Disabled bool   `json:"disabled"`
}

// glxosSyncUsers upserts the GLXOS directory into MoonCast users.
// Caller must present the same HMAC headers as SSO, and X-GLX-Role must be admin.
func (h *Handler) glxosSyncUsers(w http.ResponseWriter, r *http.Request) {
	secret := glxosSSOSecret()
	_, _, _, role, ok := verifyGLXOSSSOHeaders(r, secret, time.Now())
	if !ok || role != "admin" {
		writeJSONError(w, http.StatusForbidden, "forbidden", "需要有效的 GLXOS 管理员签名")
		return
	}

	raw, err := io.ReadAll(io.LimitReader(r.Body, 2<<20))
	if err != nil {
		writeJSONError(w, http.StatusBadRequest, "validation", "请求体无效")
		return
	}
	var body struct {
		Users []glxosSyncUserPayload `json:"users"`
	}
	if len(strings.TrimSpace(string(raw))) == 0 {
		body.Users = []glxosSyncUserPayload{}
	} else if err := json.Unmarshal(raw, &body); err != nil {
		writeJSONError(w, http.StatusBadRequest, "validation", "请求格式无效")
		return
	}
	if body.Users == nil {
		body.Users = []glxosSyncUserPayload{}
	}
	for _, item := range body.Users {
		if item.ID <= 0 {
			writeJSONError(w, http.StatusBadRequest, "validation", "用户 id 无效")
			return
		}
	}

	glxosSSOCreateMu.Lock()
	defer glxosSSOCreateMu.Unlock()

	synced := 0
	for _, item := range body.Users {
		if err := upsertGLXOSDirectoryUser(r.Context(), h.db, item); err != nil {
			writeJSONError(w, http.StatusInternalServerError, "internal", "同步用户失败")
			return
		}
		synced++
	}
	writeJSON(w, http.StatusOK, map[string]any{"synced": synced})
}

// upsertGLXOSDirectoryUser creates or updates one GLXOS account.
// Existing rows keep their password hash; playback history and library rows are not touched.
func upsertGLXOSDirectoryUser(ctx context.Context, db *database.DB, item glxosSyncUserPayload) error {
	idStr := strconv.FormatInt(item.ID, 10)
	uname := normalizeGLXOSUsername(item.Username, idStr)
	display := decodeGLXOSNickname(item.Nickname, uname)
	role := glxosRoleFromHeader(item.Role)

	u, err := db.GetUserByUsername(ctx, uname)
	if err != nil {
		return err
	}
	if u == nil {
		hash, herr := randomUnusablePasswordHash()
		if herr != nil {
			return herr
		}
		created := &database.User{
			Username:     uname,
			DisplayName:  display,
			PasswordHash: hash,
			Role:         role,
			Disabled:     item.Disabled,
		}
		if _, cerr := db.CreateUser(ctx, created); cerr != nil {
			existing, gerr := db.GetUserByUsername(ctx, uname)
			if gerr != nil {
				return gerr
			}
			if existing == nil {
				return cerr
			}
			u = existing
		} else {
			return nil
		}
	}

	u.DisplayName = display
	u.Role = role
	u.Disabled = item.Disabled
	return db.UpdateUser(ctx, u)
}
