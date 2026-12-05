`AnswerCallUseCase` can answer a call as audio or video without reading the local camera flag.

  - ABI: additive. New `AnswerCallType` and `invoke(conversationId, type)`. The existing `invoke(conversationId)` is unchanged.
  - Source: additive. Callers that omit the type keep the previous camera-flag behavior.
  - Behavior: `VIDEO` and `AUDIO` choose the AVS answer type. Omitting the type still uses the call's camera flag.
  - Migration: no action required. Pass `AnswerCallType` when the answer type should not follow the camera flag.
