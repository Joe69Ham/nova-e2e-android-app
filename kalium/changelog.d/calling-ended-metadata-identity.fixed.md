Recently ended call metadata now carries the conversation id and, when the call session has one, the call id.
A collector that starts after the call has ended still receives the latest end event.

  - ABI: additive. `RecentlyEndedCallMetadata` and `CallMetadata` gain optional parameters with defaults. `Call` gains an optional `callId`.
  - Source: existing Kotlin call sites keep compiling.
  - Behavior: the end event can be attributed to one conversation and, when both sides have a call id, to that call.
    The latest event is replayed to a new collector.
  - Migration: no action required unless a non-Kotlin consumer constructs these types without the new arguments.
