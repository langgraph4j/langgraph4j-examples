# F004 - convert Mono<> to Flow<> to handle asynchronous streams

## Instructions

in project `java-client` I want to refactor the code to convert `Mono<JsonNode>` to `Flux<ProgressNotification>` to handle asynchronous streams. 
The method like: 
```java
Mono<JsonNode> execute(String name, Map<String, Object> arguments,
                                   Consumer<ProgressNotification> progress)
```
must return `Flux<ProgressNotification>` and remove argument `Consumer<ProgressNotification> progress`. The method signature should be updated accordingly.

This change will allow handling asynchronous streams of progress notifications using the `Flux` API, providing a more reactive and non-blocking approach compared to the previous `Mono` and `Consumer` combination.
