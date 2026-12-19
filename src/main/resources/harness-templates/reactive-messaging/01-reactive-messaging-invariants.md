# Rule: Reactive Messaging & Mutiny Streams
* Never block Vert.x event loops. Use @Blocking only when invoking legacy blocking I/O.
* Prefer Uni and Multi types for reactive asynchronous pipelines.
