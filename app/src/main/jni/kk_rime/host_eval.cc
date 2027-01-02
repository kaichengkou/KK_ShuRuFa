// Host benchmark for whole-sentence and word-by-word input (see scripts/eval/run.sh).
// Usage: kk_rime_eval <shared_dir> <user_dir> sentences <tsv>   each line "pinyin<TAB>text", typed whole
//        kk_rime_eval <shared_dir> <user_dir> words <tsv>       each line "pinyin text<TAB>pinyin text…",
//                                                               typed one word after another, each committed
//                                                               and handed on as the text before the caret
// Prints one line per item (rank of the expected text, -1 when not among the first 10 or 30) and a
// summary on stderr. 他/她/它 and 的/得/地 count as the same: the pinyin cannot tell them apart.
#include <rime_api.h>

#include <chrono>
#include <algorithm>
#include <cstdio>
#include <vector>
#include "kk_touch.h"
#include "kk_core.h"
#include <cstring>
#include <fstream>
#include <sstream>
#include <string>

extern void rime_require_module_lua();
extern void rime_require_module_octagram();
extern void kk_install_corrector();
extern void kk_set_context(RimeSessionId id, const std::string& text);

static std::string norm(std::string s) {
  const char* from[] = {"她", "它", "得", "地"};
  const char* to[] = {"他", "他", "的", "的"};
  for (int i = 0; i < 4; i++)
    for (size_t p = 0; (p = s.find(from[i], p)) != std::string::npos; p += 3) s.replace(p, 3, to[i]);
  return s;
}

// The rank of `want` among the first `limit` candidates (-1 if not there); the first few into `shown`.
static int rank_of(RimeApi* api, RimeSessionId s, const std::string& want, int limit, std::string& shown) {
  int rank = -1;
  RimeCandidateListIterator it = {0};
  if (api->candidate_list_begin(s, &it)) {
    for (int i = 0; i < limit && api->candidate_list_next(&it); i++) {
      std::string c = it.candidate.text ? it.candidate.text : "";
      if (i < 3) { if (i) shown += "|"; shown += c; }
      if (rank < 0 && norm(c) == norm(want)) rank = i;
    }
    api->candidate_list_end(&it);
  }
  return rank;
}

// Replay synthetic QWERTY traces, one fixed horizontal neighbour per row.
// The same host executable measures the original graph and the weighted graph.
// Never load a personal dictionary or a recording.
static int typing_profile(RimeApi* api, const char* path) {
  struct Trial { std::string py, want; };
  std::vector<Trial> items;
  std::ifstream in(path);
  std::string line;
  while (std::getline(in, line)) {
    auto cut = line.find('\t');
    if (!cut || cut == std::string::npos || line[0] == '#') continue;
    items.push_back({line.substr(0,cut), line.substr(cut+1)});
  }
  if (items.empty()) return 2;
  auto s = api->create_session();
  api->select_schema(s, "rime_ice");
  api->set_option(s, "_kk_no_learning", True);
  for (int pass = -1; pass < 3; ++pass) {
    std::vector<long long> elapsed;
    int hits = 0, visible = 0, changes = 0, letters = 0, count = 0;
    for (auto& trial : items) {
      auto py = trial.py;
      if (py.find_first_not_of("abcdefghijklmnopqrstuvwxyz") != std::string::npos) continue;
      if (pass < 0 && count == 12) break;
      const size_t at = (17 + count * 37) % py.size();
      char neighbour = 0;
      for (std::string row : {"qwertyuiop", "asdfghjkl", "zxcvbnm"}) {
        auto i = row.find(py[at]);
        if (i == std::string::npos) continue;
        neighbour = row[i > 0 && (i+1 == row.size() || count % 2) ? i-1 : i+1];
      }
      if (!neighbour) return 3;
      if (pass == 1) py[at] = neighbour;
      ++count;
      api->clear_composition(s);
      std::string trace;
      bool was_prefix = false;
      for (size_t i = 0; i < py.size(); ++i) {
        trace += py[i];
        if (i == at && pass > 0) {
          trace += pass == 1 ? trial.py[i] : neighbour;
          trace += "D-A";
        } else trace += "-A-A";
        kk_touch::Scope scope(trace);
        const auto start = std::chrono::steady_clock::now();
        api->process_key(s, py[i], 0);
        RIME_STRUCT(RimeContext, ctx);
        if (!api->get_context(s, &ctx)) return 4;
        std::string top;
        if (ctx.menu.num_candidates && ctx.menu.candidates[0].text) top = ctx.menu.candidates[0].text;
        api->free_context(&ctx);
        elapsed.push_back(std::chrono::duration_cast<std::chrono::microseconds>(
            std::chrono::steady_clock::now() - start).count());
        bool prefix = !top.empty() && trial.want.compare(0, top.size(), top) == 0;
        if (was_prefix && !prefix) ++changes;
        was_prefix = prefix;
        ++letters;
        if (i+1 == py.size()) {
          hits += top == trial.want;
          RimeCandidateListIterator it = {0};
          if (api->candidate_list_begin(s, &it)) {
            for (int k = 0; k < 20 && api->candidate_list_next(&it); ++k) {
              if (it.candidate.text && it.candidate.text == trial.want) { ++visible; break; }
            }
            api->candidate_list_end(&it);
          }
        }
      }
    }
    if (pass < 0) continue;
    if (elapsed.empty()) return 5;
    std::sort(elapsed.begin(), elapsed.end());
    printf("profile=%s n=%d top1=%d top20=%d prefix_lost=%d letters=%d median_us=%lld p90_us=%lld\n",
           pass == 0 ? "center" : pass == 1 ? "mistap" : "border",
           count, hits, visible, changes, letters, elapsed[(elapsed.size()-1)/2],
           elapsed[(elapsed.size()*9-1)/10]);
  }
  api->destroy_session(s);
  return 0;
}

// Isolated user directory only. Exact comparison: even a particle change counts.
// Re-decode after teaching and after re-opening the session, never replay a fixed menu.
static int learning_test(RimeApi* api, const char* path) {
  struct Trial { std::string py, want; int before; bool trained; };
  std::vector<Trial> cases;
  RimeSessionId s = 0;
  auto open = [&](bool teach) {
    if (s) api->destroy_session(s);
    s = api->create_session();
    api->select_schema(s, "rime_ice");
    api->set_option(s, "_kk_no_learning", !teach);
  };
  auto inspect = [&](const std::string& py, const std::string& want, bool teach = false) {
    api->clear_composition(s);
    for (char c : py) api->process_key(s, c, 0);
    RimeCandidateListIterator it = {0};
    int rank = -1;
    if (api->candidate_list_begin(s, &it)) {
      for (int i = 0; i < 20 && api->candidate_list_next(&it); ++i) {
        if (it.candidate.text && it.candidate.text == want) { rank = i; break; }
      }
      api->candidate_list_end(&it);
    }
    if (teach && rank >= 0) {
      api->select_candidate(s, rank);
      RIME_STRUCT(RimeCommit, cm);
      if (!api->get_commit(s, &cm)) rank = -1;
      else {
        if (!cm.text || cm.text != want) rank = -1;
        api->free_commit(&cm);
      }
    }
    api->clear_composition(s);
    return rank;
  };
  open(false);
  std::ifstream in(path);
  std::string line;
  while (std::getline(in, line)) {
    const auto tab = line.find('\t');
    if (tab == std::string::npos || line[0] == '#') continue;
    auto py = line.substr(0, tab), want = line.substr(tab + 1);
    cases.push_back({py, want, inspect(py, want), false});
  }
  int plain = inspect("shujie", "世界"), weighted;
  {
    kk_touch::Scope scope("s-A-Ah-A-AuiD-Aj-A-Ai-A-Ae-A-A");
    weighted = inspect("shujie", "世界");
  }
  int restored = inspect("shujie", "世界");
  open(true);
  int trained = 0;
  for (size_t i = 0; i < cases.size(); i += 2) {
    auto& t = cases[i];
    if (t.before <= 0) continue;
    for (int rep = 0; rep < 5; ++rep)
      if (inspect(t.py, t.want, true) >= 0) t.trained = true;
    if (t.trained) ++trained;
  }
  open(false);
  int gains = 0, losses = 0, collateral = 0, absent = 0, helped = 0;
  for (auto& t : cases) {
    int rank = inspect(t.py, t.want);
    if (rank == 0 && t.before != 0) ++gains;
    if (rank != 0 && t.before == 0) { printf("lost row=%zu rank=%d\n", static_cast<size_t>(&t - cases.data()) + 1, rank); ++losses; if (!t.trained) ++collateral; }
    if (rank < 0) ++absent;
    if (t.trained && rank >= 0 && rank < t.before) ++helped;
  }
  printf("learning: n=%zu trained=%d improved=%d gains=%d losses=%d collateral=%d missing20=%d\n",
         cases.size(), trained, helped, gains, losses, collateral, absent);
  printf("touch: shujie -> 世界 zero-based rank plain=%d weighted=%d restored=%d\n", plain, weighted, restored);
  api->destroy_session(s);
  return cases.empty() || !trained || losses > gains || plain != restored || weighted < 0;
}

// Exercise the actual scratch entry point against a live, unrelated composition.
// Compare both menus at equal depth, without Android rescoring or a personal dictionary.
static int pause_test(const char* path) {
  kk::selectSchema("rime_ice");
  kk::setOption("_kk_no_learning", true);
  kk::setInput("nihao");
  auto live = kk::input();
  auto gen = kk::generation();
  std::vector<std::string> original, after;
  kk::candidates(10, &original, nullptr);
  if (live != "nihao" || original.empty()) return 2;
  std::ifstream in(path);
  std::string line;
  int count = 0, normal = 0, deep = 0, added = 0, lost = 0, different = 0;
  while (std::getline(in, line)) {
    auto cut = line.find('\t');
    if (cut == std::string::npos || cut < 12 || cut > 80) continue;
    auto raw = line.substr(0, cut), word = line.substr(cut+1);
    if (raw.find_first_not_of("abcdefghijklmnopqrstuvwxyz") != std::string::npos) continue;
    auto a = kk::query(raw, 32);
    auto b = kk::refine(raw, "", "");
    if (b.size() > 32 || kk_touch::deep_search || kk_touch::search_epoch) return 3;
    bool x = std::find(a.begin(), a.end(), word) != a.end();
    bool y = std::find(b.begin(), b.end(), word) != b.end();
    ++count;
    different += a != b;
    normal += x;
    deep += y;
    added += y && !x;
    lost += x && !y;
  }
  kk::candidates(10, &after, nullptr);
  if (!normal || !deep || live != kk::input() || gen != kk::generation() || original != after) return 4;
  const std::string example = "jintiantianqihenhao";
  kk::setOption("_kk_private", true);
  if (!kk::refine(example, "", "今天").empty()) return 5;
  kk::setOption("_kk_private", false);
  if (kk::refine(example, "", "今天").empty()) return 6;
  printf("pause n%d normal%d deep%d added%d lost%d changed%d\n", count, normal, deep, added, lost, different);
  return 0;
}

int main(int argc, char** argv) {
  if (argc < 5) { fprintf(stderr, "usage: %s shared user sentences|words tsv\n", argv[0]); return 2; }
  if (strcmp(argv[3], "pause") == 0) {
    kk::startup(argv[1], argv[2], true);
    kk::joinMaintenance();
    int status = pause_test(argv[4]);
    kk::shutdown();
    return status;
  }
  rime_require_module_lua();
  rime_require_module_octagram();
  RimeApi* api = rime_get_api();
  RIME_STRUCT(RimeTraits, t);
  t.shared_data_dir = argv[1];
  t.user_data_dir = argv[2];
  t.app_name = "rime.kk.eval";
  t.log_dir = "";
  api->setup(&t);
  api->initialize(&t);
  kk_install_corrector();
  api->start_maintenance(True);
  api->join_maintenance_thread();
  if (strcmp(argv[3], "profile") == 0) {
    int status = typing_profile(api, argv[4]);
    api->finalize();
    return status;
  }
  if (strcmp(argv[3], "learning") == 0) {
    int status = learning_test(api, argv[4]);
    api->finalize();
    return status;
  }
  const bool words = strcmp(argv[3], "words") == 0;
  std::ifstream in(argv[4]);
  std::string line;
  int n = 0, first = 0, second = 0, chars = 0, chars_first = 0;
  long long us = 0;
  RimeSessionId s = 0;
  auto fresh = [&] {
    if (s) api->destroy_session(s);
    s = api->create_session();
    api->select_schema(s, "rime_ice");
    api->set_option(s, "_kk_no_learning", True);
  };
  if (!words) fresh();
  while (std::getline(in, line)) {
    if (line.empty() || line[0] == '#') continue;
    if (words) fresh();
    std::string context;
    std::stringstream items(line);
    std::string item;
    char sep = words ? '\t' : '\n';
    while (std::getline(items, item, sep)) {
      size_t cut = item.find(words ? ' ' : '\t');
      if (cut == std::string::npos) continue;
      std::string py = item.substr(0, cut), want = item.substr(cut + 1);
      if (words) kk_set_context(s, context.size() > 24 ? context.substr(context.size() - 24) : context);
      auto t0 = std::chrono::steady_clock::now();
      for (char c : py) api->process_key(s, c, 0);
      us += std::chrono::duration_cast<std::chrono::microseconds>(std::chrono::steady_clock::now() - t0).count();
      std::string shown;
      int rank = rank_of(api, s, want, words ? 30 : 10, shown);
      n++;
      if (rank == 0) first++;
      if (rank == 0 || rank == 1) second++;
      if (want.size() == 3) { chars++; if (rank == 0) chars_first++; }
      printf("%d\t%s\t%s\t%s\n", rank, py.c_str(), want.c_str(), shown.c_str());
      if (words && rank >= 0) {
        api->select_candidate(s, rank);
        RIME_STRUCT(RimeCommit, cm);
        if (api->get_commit(s, &cm)) api->free_commit(&cm);
      }
      api->clear_composition(s);
      context += want;
    }
  }
  fprintf(stderr, "%s: %d items, first %.1f%%, first two %.1f%%", argv[3], n, 100.0 * first / n, 100.0 * second / n);
  if (words && chars) fprintf(stderr, ", single characters %.1f%% (%d)", 100.0 * chars_first / chars, chars);
  fprintf(stderr, ", %.1f ms per item\n", us / 1000.0 / n);
  if (s) api->destroy_session(s);
  api->finalize();
  return 0;
}
