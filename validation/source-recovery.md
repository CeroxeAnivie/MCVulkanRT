# V7 source recovery

The boundary is the last MC source state before the user requested V8 performance work at
2026-10-27 11:58:32 Asia/Shanghai (03:58:32.468 UTC). The original work was not committed
as a standalone V7 revision. Recovery reverses all 42 successful subsequent source edits
from the recorded operations; every reverse hunk matched exactly. The temporary shared
lighting experiment was already restored by its author and is excluded from reversal.

The complete later source is preserved in commit 019fa6147ac9715afc2091702b2de178d82793b0.
This recovered state uses RTRendererAPI 6.0.0 and runtime source compilation, before the
subsequent precompiled shader and renderer lifecycle performance changes. It is a historical
recovery, not a claim that manual visual acceptance or current performance has passed.
