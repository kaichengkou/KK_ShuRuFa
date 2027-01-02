# Same pinned source as the privacy guards. Fail if upstream changes the hooks.
set(path "${CMAKE_CURRENT_SOURCE_DIR}/librime/src/rime/algo/syllabifier.cc")
file(READ "${path}" src)
if(NOT src MATCHES "kk_touch::Edges")
  string(REPLACE "namespace rime {" "#define KK_TOUCH_GRAPH\n#include \"../../../../kk_rime/kk_touch.h\"\nnamespace rime {" src "${src}")
  string(REPLACE "  if (input.empty())" "  const bool kk_aligned = corrector_ && kk_touch::aligned(input);\n  if (input.empty())" src "${src}")
  string(REPLACE "    size_t leading_gap = begin_pos - current_pos;"
    "    kk_touch::Edges kk_edges;\n    if (kk_aligned) kk_edges.extend(prism, input, begin_pos, matches);\n    size_t leading_gap = begin_pos - current_pos;" src "${src}")
  string(REPLACE "props.credibility = kCorrectionCredibility;"
    "props.credibility = kk_edges.score(m.value, m.length, kCorrectionCredibility);" src "${src}")
  if(NOT src MATCHES "kk_edges.score" OR NOT src MATCHES "kk_edges.extend" OR NOT src MATCHES "kk_touch::aligned" OR NOT src MATCHES "kk_touch.h")
    message(FATAL_ERROR "Cannot integrate touch-weighted syllable search into this librime")
  endif()
  file(WRITE "${path}" "${src}")
endif()

# Only a pause query can widen the beam. A new key cancels the private graph,
# never a live composition or a teaching session.
set(poet "${CMAKE_CURRENT_SOURCE_DIR}/librime/src/rime/gear/poet.cc")
file(READ "${poet}" poet_src)
if(NOT poet_src MATCHES "kk_touch::deep_search")
  string(REPLACE "#include <rime/gear/poet.h>" "#include <rime/gear/poet.h>\n#include \"../../../../kk_rime/kk_touch.h\"" poet_src "${poet_src}")
  string(REPLACE "  size_t beam_width ="
    "  if (kk_touch::deep_search) max_sentences = 32;\n  size_t beam_width =" poet_src "${poet_src}")
  string(REPLACE "for (const auto& source_line : source_state) {"
    "for (const auto& source_line : source_state) {\n        if (kk_touch::interrupted()) return {};" poet_src "${poet_src}")
  if(NOT poet_src MATCHES "kk_touch::deep_search" OR NOT poet_src MATCHES "kk_touch::interrupted" OR NOT poet_src MATCHES "kk_touch.h")
    message(FATAL_ERROR "Cannot integrate cancellable pause search into this librime")
  endif()
  file(WRITE "${poet}" "${poet_src}")
endif()
