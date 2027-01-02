#!/bin/bash
# Whole-sentence and word-by-word benchmark on the host engine, for choosing the grammar model and
# its settings. Usage:
#   scripts/eval/run.sh <kk_rime_eval> <shared dir> [<wanxiang-lts-zh-hans.gram>]
# kk_rime_eval is built with -DKK_HOST_TEST=ON (app/src/main/jni); the shared dir is the Rime data
# as the APK bundles it (app/build/generated/rimeAssets/rime after ./gradlew :app:prepareRimeData).
# Prints a Markdown table. The patches mirror RimeEngine.writeUserConfig and Grammar.patch: keep
# them in step.
set -euo pipefail
eval_bin=$(realpath "$1"); shared=$(realpath "$2"); wanxiang=""
if [[ $# -ge 3 && "$3" != --* ]]; then wanxiang=$(realpath "$3"); fi
here=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT

base='patch:
  menu/page_size: 10
  translator/enable_correction: true
  speller/algebra:
    - erase/^hm$/
    - erase/^m$/
    - erase/^n$/
    - erase/^ng$/
    - abbrev/^([a-z]).+$/$1/
    - abbrev/^([zcs]h).+$/$1/
    - derive/^([nl])ve$/$1ue/
    - derive/^([jqxy])u/$1v/
    - derive/^([nl])ue$/$1ve/
    - derive/^([jqxy])v/$1u/
  engine/filters/@before 0: lua_filter@*kk_typo_mark
  engine/filters/+:
    - lua_filter@*kk_split
    - lua_filter@*kk_emoji_order
    - lua_filter@*kk_muted
'
builtin='  grammar/language: zh-hans-t-essay-bgw
  grammar/collocation_max_length: 4
  grammar/collocation_min_length: 3
  grammar/collocation_penalty: -12
  grammar/non_collocation_penalty: -10
  grammar/weak_collocation_penalty: -100
  grammar/rear_penalty: -20
  translator/contextual_suggestions: true
  translator/max_sentences: 8
'
wanxiang_patch='  grammar/language: wanxiang-lts-zh-hans
  grammar/collocation_max_length: 6
  grammar/collocation_min_length: 3
  grammar/collocation_penalty: -14
  grammar/non_collocation_penalty: -6
  grammar/weak_collocation_penalty: -100
  grammar/rear_penalty: -20
  translator/max_homophones: 8
  translator/max_sentences: 8
'

if [[ "${3:-}" = --profile ]]; then
  case "${4:-}" in
    3|8|16|32) builtin=$(sed -E "s/max_sentences: [0-9]+/max_sentences: $4/" <<< "$builtin"); builtin+=$'\n' ;;
    "") ;;
    *) exit 2 ;;
  esac
  mkdir -p "$work/profile"
  printf '%s%s' "$base" "$builtin" > "$work/profile/rime_ice.custom.yaml"
  "$eval_bin" "$shared" "$work/profile" profile "$here/sentences.tsv" 2>"$work/engine.log"
  exit
fi
if [ "${3:-}" = --pause ]; then
  mkdir -p "$work/pause"
  printf '%s%s' "$base" "$builtin" > "$work/pause/rime_ice.custom.yaml"
  "$eval_bin" "$shared" "$work/pause" pause "$here/sentences.tsv" 2>"$work/engine.log"
  exit 0
fi
if [ "${3:-}" = --learning ]; then
  mkdir -p "$work/learning"
  printf '%s%s' "$base" "$builtin" > "$work/learning/rime_ice.custom.yaml"
  "$eval_bin" "$shared" "$work/learning" learning "$here/sentences.tsv" 2>"$work/engine.log"
  exit
fi

variant() {  # name, patch
  local u="$work/$1"; mkdir -p "$u"
  printf '%s%s' "$base" "$2" > "$u/rime_ice.custom.yaml"
  [ -n "$wanxiang" ] && ln -s "$wanxiang" "$u/wanxiang-lts-zh-hans.gram"
  local s w
  s=$("$eval_bin" "$shared" "$u" sentences "$here/sentences.tsv" 2>&1 >"$work/$1.sentences" | grep '^sentences:')
  w=$("$eval_bin" "$shared" "$u" words "$here/words.tsv" 2>&1 >"$work/$1.words" | grep '^words:')
  echo "| $1 | ${s#sentences: } | ${w#words: } |"
}

echo "| 配置 | 整句（163 句） | 逐词（带上文） |"
echo "|---|---|---|"
variant "无语法模型" ""
variant "八股文（内置）" "$builtin"
if [ -n "$wanxiang" ]; then
  variant "万象 · 上文感知关" "$wanxiang_patch  translator/contextual_suggestions: false
"
  variant "万象 · 上文感知开" "$wanxiang_patch  translator/contextual_suggestions: true
"
fi
