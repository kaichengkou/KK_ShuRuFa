// 上文感知: the text before the caret, handed to Rime as its latest commit. With
// translator/contextual_suggestions on, the grammar model then weighs the first word of a new
// composition by what it follows ("我想" + "shi" → 试 before 是), the way it already weighs a
// sentence's later words by its earlier ones. Rime's own history only knows what Rime committed,
// and it goes stale when the caret moves or the field changes; the keyboard knows the field.

#include <rime/commit_history.h>
#include <rime/context.h>
#include <rime/service.h>
#include <rime_api.h>

#include <string>

void kk_set_context(RimeSessionId id, const std::string& text) {
  auto session = rime::Service::instance().GetSession(id);
  if (!session) return;
  rime::Context* ctx = session->context();
  if (!ctx) return;
  // an empty record still hides an older commit: no text before the caret means no context
  ctx->commit_history().Push(rime::CommitRecord("kk", text));
}
