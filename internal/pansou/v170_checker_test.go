package pansou

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"net/url"
	"sync/atomic"
	"testing"
	"time"

	"golang.org/x/time/rate"

	"mooncast/internal/quark"
)

type rewriteCheckTransport struct {
	target *url.URL
	base   http.RoundTripper
}

func (t *rewriteCheckTransport) RoundTrip(req *http.Request) (*http.Response, error) {
	cp := req.Clone(req.Context())
	cp.URL.Scheme = t.target.Scheme
	cp.URL.Host = t.target.Host
	cp.Host = t.target.Host
	return t.base.RoundTrip(cp)
}

func TestQuarkLinkChecker_CircuitBreakerAndSingleHitCooldown(t *testing.T) {
	var hits atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits.Add(1)
		w.WriteHeader(421)
		_, _ = w.Write([]byte(`{"code":15009,"message":"acc_forbid"}`))
	}))
	defer srv.Close()
	u, _ := url.Parse(srv.URL)

	chk := NewQuarkLinkChecker(nil)
	chk.limiter = rate.NewLimiter(rate.Inf, 100)
	chk.http = &http.Client{
		Transport: &rewriteCheckTransport{target: u, base: srv.Client().Transport},
		Timeout:   3 * time.Second,
	}

	// 1. 单次命中 HTTP 421 / 15009 即刻进入 3 分钟冷却（不再需要连续两次）
	st, _, _, _ := chk.CheckOneWithMeta(context.Background(), "https://pan.quark.cn/s/abc123456789", "")
	if st != checkStateUncertain {
		t.Fatalf("expected uncertain on 421, got %s", st)
	}
	if !chk.IsRateLimited() {
		t.Fatal("expected immediate cooldown after single 421/15009 hit")
	}
	// 冷却期内第二条链接不得再发网络请求
	st2, _, _, _ := chk.CheckOneWithMeta(context.Background(), "https://pan.quark.cn/s/def987654321", "")
	if st2 != checkStateUncertain || hits.Load() != 1 {
		t.Fatalf("expected 0 extra network hits during cooldown, got hits=%d st2=%s", hits.Load(), st2)
	}

	// 2. 全局主熔断器开启时，全新 checker 也立即跳过实时验活
	chk2 := NewQuarkLinkChecker(nil)
	chk2.http = chk.http
	cb := quark.NewCircuitBreaker(nil)
	cb.RecordTrip(errors.New("夸克 HTTP 421: 15009"), "test")
	chk2.SetCircuitBreaker(cb)
	if !chk2.IsRateLimited() {
		t.Fatal("expected checker to report rate limited when global CircuitBreaker is open")
	}
	before := hits.Load()
	_, _, _, _ = chk2.CheckOneWithMeta(context.Background(), "https://pan.quark.cn/s/xyz111222333", "")
	if hits.Load() != before {
		t.Fatal("expected zero upstream calls when global CircuitBreaker is open")
	}
}
