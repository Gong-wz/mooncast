package quark

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"golang.org/x/time/rate"
)

type v170RewriteTransport struct {
	target *url.URL
	base   http.RoundTripper
}

func (t *v170RewriteTransport) RoundTrip(req *http.Request) (*http.Response, error) {
	cp := req.Clone(req.Context())
	cp.URL.Scheme = t.target.Scheme
	cp.URL.Host = t.target.Host
	cp.Host = t.target.Host
	return t.base.RoundTrip(cp)
}

func newMockQuarkClient(t *testing.T, handler http.HandlerFunc) (*Client, *httptest.Server) {
	t.Helper()
	srv := httptest.NewServer(handler)
	t.Cleanup(srv.Close)
	u, err := url.Parse(srv.URL)
	if err != nil {
		t.Fatal(err)
	}
	c, err := NewClient(nil, nil)
	if err != nil {
		t.Fatal(err)
	}
	c.limiter = rate.NewLimiter(rate.Inf, 100)
	c.cookie = "mock=1"
	c.SetHTTPClient(&http.Client{
		Transport: &v170RewriteTransport{target: u, base: srv.Client().Transport},
		Timeout:   5 * time.Second,
	})
	return c, srv
}

func TestTVClient_ListStreamingQualities_CacheAndSingleflight(t *testing.T) {
	var hits atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits.Add(1)
		time.Sleep(30 * time.Millisecond)
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write([]byte(`{"status":200,"errno":0,"data":{"video_info":[{"resolution":"high","format":"m3u8","url":"https://cdn.quark.cn/a.m3u8","accessable":1,"width":1280,"height":720}]}}`))
	}))
	defer srv.Close()

	tv := NewTVClient("dev1", "ref1", "acc1", time.Now().Add(time.Hour))
	tv.apiBase = srv.URL
	tv.limiter = rate.NewLimiter(rate.Inf, 100)

	var wg sync.WaitGroup
	for i := 0; i < 8; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			list, best, err := tv.ListStreamingQualities(context.Background(), "fid_sf_1", StreamingPreference{PreferredResolution: "4k", AllowDolby: true})
			if err != nil {
				t.Errorf("unexpected err: %v", err)
				return
			}
			if len(list) != 1 || best == nil {
				t.Errorf("expected 1 quality, got %d", len(list))
			}
		}()
	}
	wg.Wait()

	// 再串行调用一次应直接命中缓存
	list, _, err := tv.ListStreamingQualities(context.Background(), "fid_sf_1", StreamingPreference{PreferredResolution: "4k", AllowDolby: true})
	if err != nil || len(list) != 1 {
		t.Fatalf("second cached call failed: err=%v len=%d", err, len(list))
	}
	if got := hits.Load(); got != 1 {
		t.Fatalf("expected exactly 1 upstream streaming call via singleflight+cache, got %d", got)
	}
}

func TestClient_ResolveDownload_CacheAndInvalidate(t *testing.T) {
	var hits atomic.Int32
	c, _ := newMockQuarkClient(t, func(w http.ResponseWriter, r *http.Request) {
		if strings.HasSuffix(r.URL.Path, pathDownload) {
			n := hits.Add(1)
			w.Header().Set("Content-Type", "application/json")
			_, _ = fmt.Fprintf(w, `{"status":200,"code":0,"data":[{"fid":"f1","file_name":"demo.mkv","size":1024,"download_url":"https://dl.quark.cn/v%d"}]}`, n)
			return
		}
		http.NotFound(w, r)
	})

	d1, err := c.ResolveDownload(context.Background(), "f1", "ua")
	if err != nil {
		t.Fatal(err)
	}
	d2, err := c.ResolveDownload(context.Background(), "f1", "ua")
	if err != nil {
		t.Fatal(err)
	}
	if d1.URL != d2.URL || hits.Load() != 1 {
		t.Fatalf("expected cached download url on 2nd call, hits=%d u1=%s u2=%s", hits.Load(), d1.URL, d2.URL)
	}

	c.InvalidateDownloadCache("f1")
	d3, err := c.ResolveDownload(context.Background(), "f1", "ua")
	if err != nil {
		t.Fatal(err)
	}
	if d3.URL == d1.URL || hits.Load() != 2 {
		t.Fatalf("expected fresh url after invalidate, hits=%d u1=%s u3=%s", hits.Load(), d1.URL, d3.URL)
	}
}

func TestClient_PermanentDelete_Batches50(t *testing.T) {
	var trashCalls, recycleListCalls, recycleDelCalls atomic.Int32
	c, _ := newMockQuarkClient(t, func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		switch {
		case strings.HasSuffix(r.URL.Path, pathTrash):
			trashCalls.Add(1)
			_, _ = w.Write([]byte(`{"status":200,"code":0,"data":{}}`))
		case strings.HasSuffix(r.URL.Path, pathRecycleList):
			recycleListCalls.Add(1)
			var list []map[string]any
			for i := 0; i < 60; i++ {
				list = append(list, map[string]any{
					"fid":       fmt.Sprintf("fid_%02d", i),
					"record_id": fmt.Sprintf("rec_%02d", i),
				})
			}
			raw, _ := json.Marshal(map[string]any{
				"status":   200,
				"code":     0,
				"data":     map[string]any{"list": list},
				"metadata": map[string]any{"_total": len(list)},
			})
			_, _ = w.Write(raw)
		case strings.HasSuffix(r.URL.Path, pathRecycleDel):
			recycleDelCalls.Add(1)
			_, _ = w.Write([]byte(`{"status":200,"code":0,"data":{}}`))
		default:
			http.NotFound(w, r)
		}
	})

	ids := make([]string, 60)
	for i := range ids {
		ids[i] = fmt.Sprintf("fid_%02d", i)
	}
	if err := c.PermanentDelete(context.Background(), ids); err != nil {
		t.Fatalf("PermanentDelete failed: %v", err)
	}
	if trashCalls.Load() != 2 || recycleDelCalls.Load() != 2 {
		t.Fatalf("expected 2 batched calls (50+10), got trash=%d recycleDel=%d recycleList=%d",
			trashCalls.Load(), recycleDelCalls.Load(), recycleListCalls.Load())
	}
}

func TestClient_InspectShareFiles_AutoExpandCap200AndDepth10(t *testing.T) {
	var detailCalls atomic.Int32
	c, _ := newMockQuarkClient(t, func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		if strings.Contains(r.URL.Path, "/share/sharepage/token") {
			_, _ = w.Write([]byte(`{"status":200,"code":0,"data":{"stoken":"st1","title":"BigPack"}}`))
			return
		}
		if strings.Contains(r.URL.Path, "/share/sharepage/detail") {
			pdir := r.URL.Query().Get("pdir_fid")
			detailCalls.Add(1)
			if pdir == "0" {
				var list []map[string]any
				for i := 0; i < 215; i++ {
					list = append(list, map[string]any{
						"fid":       fmt.Sprintf("dir_%03d", i),
						"file_name": fmt.Sprintf("Season_%03d", i),
						"dir":       true,
					})
				}
				raw, _ := json.Marshal(map[string]any{
					"status":   200,
					"code":     0,
					"data":     map[string]any{"list": list},
					"metadata": map[string]any{"_total": len(list)},
				})
				_, _ = w.Write(raw)
				return
			}
			_, _ = fmt.Fprintf(w, `{"status":200,"code":0,"data":{"list":[{"fid":"v_%s","file_name":"ep1.mkv","dir":false,"size":100}]},"metadata":{"_total":1}}`, pdir)
			return
		}
		http.NotFound(w, r)
	})

	res, err := c.InspectShareFilesDetailed(context.Background(), "https://pan.quark.cn/s/bigpack12345", "")
	if err != nil {
		t.Fatalf("InspectShareFilesDetailed failed: %v", err)
	}
	// 1 次根目录 + 200 次自动展开子目录 = 201 次，后 15 个目录原样保留为文件夹条目
	if got := detailCalls.Load(); got != 201 {
		t.Fatalf("expected 201 detail calls (1 root + 200 capped subdirs), got %d", got)
	}
	if !res.Truncated {
		t.Fatalf("expected Truncated=true when >200 subdirs")
	}
	if len(res.Items) != 215 {
		t.Fatalf("expected 200 expanded files + 15 preserved folder items = 215, got %d", len(res.Items))
	}
}

func TestClient_InspectShareFilesDetailed_Depth10AndCycleProtection(t *testing.T) {
	// 1) 10 层嵌套正常展开，11 层触发截断并保留未展开目录；2) 环形引用不无限递归
	c, _ := newMockQuarkClient(t, func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		if strings.Contains(r.URL.Path, "/share/sharepage/token") {
			_, _ = w.Write([]byte(`{"status":200,"code":0,"data":{"stoken":"st1","title":"DeepPack"}}`))
			return
		}
		if strings.Contains(r.URL.Path, "/share/sharepage/detail") {
			pdir := r.URL.Query().Get("pdir_fid")
			switch pdir {
			case "0":
				_, _ = w.Write([]byte(`{"status":200,"code":0,"data":{"list":[{"fid":"d1","file_name":"L1","dir":true}]},"metadata":{"_total":1}}`))
			case "d1", "d2", "d3", "d4", "d5", "d6", "d7", "d8", "d9":
				lvl := pdir[1:]
				var next int
				_, _ = fmt.Sscanf(lvl, "%d", &next)
				next++
				_, _ = fmt.Fprintf(w, `{"status":200,"code":0,"data":{"list":[{"fid":"d%d","file_name":"L%d","dir":true}]},"metadata":{"_total":1}}`, next, next)
			case "d10":
				// depth=10 时仍可读取 d10 内部：放一个视频和一个第11层目录 + 一个回环目录 d1
				_, _ = w.Write([]byte(`{"status":200,"code":0,"data":{"list":[{"fid":"v10","file_name":"ep10.mkv","dir":false,"file_type":1,"size":123},{"fid":"d11","file_name":"L11","dir":true},{"fid":"d1","file_name":"LoopBack","dir":true}]},"metadata":{"_total":3}}`))
			default:
				t.Fatalf("unexpected pdir_fid=%s (should not expand d11 or loop d1)", pdir)
			}
			return
		}
		http.NotFound(w, r)
	})

	res, err := c.InspectShareFilesDetailed(context.Background(), "https://pan.quark.cn/s/deeppack1234", "")
	if err != nil {
		t.Fatalf("InspectShareFilesDetailed failed: %v", err)
	}
	if !res.Truncated {
		t.Fatal("expected Truncated=true due to d11 exceeding depth 10")
	}
	hasVideo := false
	hasD11 := false
	for _, it := range res.Items {
		if it.FID == "v10" && it.IsVideo {
			hasVideo = true
		}
		if it.FID == "d11" && it.IsDir {
			hasD11 = true
		}
	}
	if !hasVideo || !hasD11 {
		t.Fatalf("expected v10 video and d11 unexpanded dir, got %+v", res.Items)
	}
}

func TestScopedStreamToken_GuestCapAndNativeClientTypes(t *testing.T) {
	secret := "test-secret-123"
	fid := "fid_abc"

	resp := &PlayResponse{
		FileID:          fid,
		RecommendedMode: "original",
		RecommendedRes:  "4k",
		Original:        &OriginalStream{Stream302URL: "/api/v1/stream/302/fid_abc?mode=original&token=old"},
		Transcodes: []TranscodeStream{
			{Resolution: "4k", Stream302URL: "/api/v1/stream/302/fid_abc?res=4k&mode=transcode&token=old"},
			{Resolution: "high", Stream302URL: "/api/v1/stream/302/fid_abc?res=high&mode=transcode&token=old", M3U8URL: "/api/v1/stream/m3u8/fid_abc?res=high&token=old"},
		},
	}
	CapPlayForMaxResWithSecret(secret, resp, "high")
	if resp.Original != nil {
		t.Fatal("expected Original stripped for high-capped guest")
	}
	if len(resp.Transcodes) != 1 || resp.Transcodes[0].Resolution != "high" {
		t.Fatalf("expected only high transcode kept, got %+v", resp.Transcodes)
	}
	u, err := url.Parse(resp.Transcodes[0].Stream302URL)
	if err != nil {
		t.Fatal(err)
	}
	tok := u.Query().Get("token")
	scope, ok := ParseStreamToken(secret, fid, tok)
	if !ok {
		t.Fatal("expected valid scoped stream token")
	}
	if scope.AllowOriginal {
		t.Fatal("guest scoped token must disallow original")
	}
	if ResolutionRank("4k") <= ResolutionRank(scope.MaxRes) {
		t.Fatalf("expected 4k to exceed guest scope maxRes=%s", scope.MaxRes)
	}

	// 兼容旧 2 段式登录态 Token
	legacyTok := SignStreamToken(secret, fid, time.Hour)
	legacyScope, ok := ParseStreamToken(secret, fid, legacyTok)
	if !ok || !legacyScope.AllowOriginal || legacyScope.MaxRes != "4k" {
		t.Fatalf("unexpected legacy scope: ok=%v scope=%+v", ok, legacyScope)
	}

	// 原生端标识补齐
	for _, ct := range []string{"apk", "android", "android_mobile", "android_tv", "tv", "desktop"} {
		if !isNativeClientType(ct) {
			t.Fatalf("expected %s to be recognized as native client", ct)
		}
	}
}
