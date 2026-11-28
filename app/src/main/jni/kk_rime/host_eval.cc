// Host benchmark for whole-sentence and word-by-word input (see scripts/eval/run.sh).
// Usage: kk_rime_eval <shared_dir> <user_dir> sentences <tsv>   each line "pinyin<TAB>text", typed whole
//        kk_rime_eval <shared_dir> <user_dir> words <tsv>       each line "pinyin text<TAB>pinyin text…",
//                                                               typed one word after another, each committed
//                                                               and handed on as the text before the caret
// Prints one line per item (rank of the expected text, -1 when not among the first 10 or 30) and a
// summary on stderr. 他/她/它 and 的/得/地 count as the same: the pinyin cannot tell them apart.
#include <rime_api.h>

#include <chrono>
#include <cstdio>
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

int main(int argc, char** argv) {
  if (argc < 5) { fprintf(stderr, "usage: %s shared user sentences|words tsv\n", argv[0]); return 2; }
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
