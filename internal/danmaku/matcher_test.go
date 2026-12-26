package danmaku

import (
	"encoding/json"
	"testing"
)

func TestParseMatchQueryAndAntiMismatch(t *testing.T) {
	// 1. 电影《功夫》绝不能错配《功夫熊猫》
	pq := ParseMatchQuery(MatchRequest{
		FileName:    "功夫.Kung.Fu.Hustle.2004.Remux.mkv",
		MediaType:   "movie",
		DurationSec: 5940,
	})
	if pq.CleanTitle != "功夫" || pq.Year != 2004 {
		t.Fatalf("unexpected parse: %+v", pq)
	}
	if sc, rej := ScoreCandidate(pq, AnimeCandidate{
		Provider: "iqiyi", Title: "功夫熊猫", MediaType: "movie", Year: 2008,
	}); rej == "" || sc >= MinCandidateScore {
		t.Fatalf("expected 功夫熊猫 rejected for 功夫, got sc=%d rej=%s", sc, rej)
	}
	if sc, rej := ScoreCandidate(pq, AnimeCandidate{
		Provider: "iqiyi", Title: "功夫", MediaType: "movie", Year: 2004,
	}); rej != "" || sc < 140 {
		t.Fatalf("expected exact 功夫(2004) high score, got sc=%d rej=%s", sc, rej)
	}

	// 2. 《庆余年》第二季(2024) 必须拒绝 2026 第三季预告 & 2019 第一季
	pqS2 := ParseMatchQuery(MatchRequest{
		FileName:  "庆余年.第二季.S02E01.2160p.HQ.mkv",
		MediaType: "tv",
		Year:      2024,
	})
	if pqS2.Season != 2 || pqS2.Episode != 1 {
		t.Fatalf("expected S2E1, got %+v", pqS2)
	}
	if _, rej := ScoreCandidate(pqS2, AnimeCandidate{
		Provider: "tencent", Title: "庆余年第三季", MediaType: "tv", Year: 2026,
	}); rej == "" {
		t.Fatal("expected 庆余年第三季 rejected for S2")
	}
	if _, rej := ScoreCandidate(pqS2, AnimeCandidate{
		Provider: "tencent", Title: "庆余年", MediaType: "tv", Year: 2019,
	}); rej == "" {
		t.Fatal("expected 庆余年(2019 S1) rejected for S2(2024)")
	}
	if sc, rej := ScoreCandidate(pqS2, AnimeCandidate{
		Provider: "tencent", Title: "庆余年第二季", MediaType: "tv", Year: 2024,
	}); rej != "" || sc < 150 {
		t.Fatalf("expected 庆余年第二季 accepted, got sc=%d rej=%s", sc, rej)
	}

	// 3. 真人剧《三体》(2023) 必须拒绝动画版《三体》
	pq3Body := ParseMatchQuery(MatchRequest{
		Title: "三体", FileName: "三体.Three-Body.2023.S01E05.4K.mkv", MediaType: "tv", Year: 2023,
	})
	if _, rej := ScoreCandidate(pq3Body, AnimeCandidate{
		Provider: "bilibili", Title: "三体", MediaType: "anime", Year: 2022, Channel: "国创",
	}); rej == "" {
		t.Fatal("expected anime 三体 rejected for live-action tv 三体")
	}

	// 4. 爱奇艺片花必须一票否决
	pqKB := ParseMatchQuery(MatchRequest{Title: "狂飙", MediaType: "tv", Year: 2023, Episode: 1})
	if _, rej := ScoreCandidate(pqKB, AnimeCandidate{
		Provider: "iqiyi", Title: "强哥强被捕入狱 #狂飙", Channel: "片花",
	}); rej == "" {
		t.Fatal("expected 片花 rejected")
	}
}

func TestValidateCommentStream_DurationAndPeakShare(t *testing.T) {
	// 120 分钟电影抓到只有 20 分钟的弹幕（疑似错配短片/单集剧）必须拒绝
	shortItems := make([]Comment, 200)
	for i := range shortItems {
		shortItems[i] = Comment{TimeSec: float64(i * 6), Mode: ModeScroll, Color: DefaultColorRGB, Text: "test"}
	}
	pqMovie := ParsedQuery{MediaType: "movie"}
	if _, ok, reason := ValidateCommentStream(shortItems, pqMovie, 7200); ok {
		t.Fatalf("expected short stream rejected for 120m movie, reason=%s", reason)
	}

	// 正常覆盖全片 115 分钟的电影弹幕应通过
	goodItems := make([]Comment, 200)
	for i := range goodItems {
		goodItems[i] = Comment{TimeSec: float64(i * 35), Mode: ModeScroll, Color: DefaultColorRGB, Text: "good"}
	}
	if _, ok, reason := ValidateCommentStream(goodItems, pqMovie, 7200); !ok {
		t.Fatalf("expected full movie stream accepted, rejected=%s", reason)
	}
}

func TestCleanAndSampleAndCompactJSON(t *testing.T) {
	var raw []Comment
	for i := 0; i < 100; i++ {
		raw = append(raw, Comment{TimeSec: 10.5, Mode: ModeScroll, Color: 0xFF0000, Text: "刷屏刷屏"})
	}
	cleaned := CleanAndSampleComments(raw, 50)
	if len(cleaned) != 2 {
		t.Fatalf("expected duplicate spam capped at 2 per 2s window, got %d", len(cleaned))
	}
	b, err := json.Marshal(cleaned[0])
	if err != nil {
		t.Fatal(err)
	}
	if string(b) != `[10.5,1,16711680,"刷屏刷屏"]` {
		t.Fatalf("unexpected compact JSON: %s", string(b))
	}
	var decoded Comment
	if err := json.Unmarshal(b, &decoded); err != nil {
		t.Fatal(err)
	}
	if decoded.Text != "刷屏刷屏" || decoded.Color != 16711680 || decoded.TimeSec != 10.5 {
		t.Fatalf("unexpected decoded comment: %+v", decoded)
	}
}

func TestCacheDiskAndMem(t *testing.T) {
	c := NewCache(t.TempDir(), nil)
	resp := &MatchResponse{
		Matched: true,
		Meta:    MatchMeta{Provider: "iqiyi", Title: "狂飙", Count: 1},
		Items:   []Comment{{TimeSec: 12.3, Mode: ModeScroll, Color: DefaultColorRGB, Text: "高能"}},
	}
	c.Set("k1", resp)
	got, ok := c.Get("k1")
	if !ok || !got.Matched || len(got.Items) != 1 || got.Items[0].Text != "高能" {
		t.Fatalf("cache hit mismatch: ok=%v got=%+v", ok, got)
	}
	// 清空内存验证 L2 磁盘 gzip 回读
	c.mu.Lock()
	c.mem = make(map[string]memCacheEntry)
	c.mu.Unlock()
	got2, ok2 := c.Get("k1")
	if !ok2 || !got2.Matched || len(got2.Items) != 1 || got2.Items[0].Text != "高能" {
		t.Fatalf("disk cache hit mismatch: ok=%v got=%+v", ok2, got2)
	}
}
