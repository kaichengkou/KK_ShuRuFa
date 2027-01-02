#pragma once
#include <algorithm>
#include <atomic>
#include <string>
#include <string_view>
#include <vector>

// Like CyIME's RefreshTouch, match the entire raw code, then cost each
// spelling separately. Borrowed only for one dispatch, never a global history.
namespace kk_touch {
// Only speculative dictionary reads observe cancellation. An actual key,
// commit or learning operation may never be interrupted half way through.
inline std::atomic<unsigned> query_epoch{0};
inline thread_local const unsigned* search_epoch = nullptr;
inline thread_local bool deep_search = false;
struct Scratch {
  const unsigned* old;
  bool prev;
  explicit Scratch(const unsigned& epoch, bool deep = false)
      : old(search_epoch), prev(deep_search) {
    search_epoch = &epoch;
    deep_search = deep;
  }
  ~Scratch() { search_epoch = old; deep_search = prev; }
};
inline bool interrupted() {
  return search_epoch && *search_epoch != query_epoch.load(std::memory_order_relaxed);
}

inline thread_local std::string_view trace;
struct Scope {
  std::string_view old;
  explicit Scope(std::string_view value) : old(trace) { trace = value; }
  ~Scope() { trace = old; }
};
inline bool aligned(std::string_view raw) {
  if (raw.empty() || raw.size() > 96 || trace.size() != raw.size() * 5) return false;
  for (size_t i = 0; i < raw.size(); ++i)
    if (trace[i * 5] != raw[i] || raw[i] < 'a' || raw[i] > 'z') return false;
  return true;
}

#ifdef KK_TOUCH_GRAPH
struct Edge { int id; size_t length; int cost; };
struct Edges {
  std::vector<Edge> found;
  double score(int id, size_t length, double fallback) const {
    for (auto& e : found)
      if (e.id == id && e.length == length) fallback = std::max(fallback, -0.1 * e.cost);
    return fallback;
  }
  template<class Prism, class Matches>
  void extend(Prism& prism, std::string_view input, size_t start, Matches& matches) {
    // One deviation per syllable, several possible along a sentence.
    const size_t n = std::min<size_t>(6, input.size() - start);
    if (n < 2) return;
    for (size_t i = 0; i < n; ++i) {
      for (size_t j : {1u, 3u}) {
        const size_t at = (start + i) * 5 + j;
        const char alt = trace[at];
        const int cost = trace[at + 1] - 'A';
        if (alt < 'a' || alt > 'z' || alt == input[start + i] || cost < 0 || cost > 32) continue;
        std::string variant(input.substr(start, n));
        variant[i] = alt;
        Matches hits;
        prism.CommonPrefixSearch(variant, &hits);
        for (auto& hit : hits) {
          if (hit.length <= i || hit.length < 2) continue;
          bool normal = false;
          for (auto a = prism.QuerySpelling(hit.value); !a.exhausted(); a.Next()) {
            auto props = a.properties();
            if (props.type == rime::kNormalSpelling && !props.is_correction) { normal = true; break; }
          }
          if (!normal) continue;
          found.push_back({static_cast<int>(hit.value), hit.length, std::max(3, cost)});
          if (std::none_of(matches.begin(), matches.end(), [&](const auto& m) {
                return m.value == hit.value && m.length == hit.length;
              })) matches.push_back(hit);
        }
      }
    }
  }
};
#endif
}  // namespace kk_touch
