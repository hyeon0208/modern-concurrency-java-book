# `TaskExecutorAdapter` — 어댑터 패턴

## 출발점이 되는 코드

```java
@Bean
public AsyncTaskExecutor applicationTaskExecutor() {
    return new TaskExecutorAdapter(Executors.newVirtualThreadPerTaskExecutor());
}
```

여기서 `TaskExecutorAdapter` 가 하는 일은 **"JDK 의 `Executor` 를 Spring 의 `AsyncTaskExecutor` 로 바꿔주는 어댑터"** 입니다. 이름 그대로 [어댑터 패턴](https://en.wikipedia.org/wiki/Adapter_pattern) 의 전형적인 사례.

## 왜 어댑터가 필요한가 — 타입 계층 불일치

JDK 와 Spring 은 익스큐터 추상화를 **각자 따로** 만들어 놓았습니다.

### JDK 표준 (`java.util.concurrent`)

```
Executor
  ├─ execute(Runnable)
  └─ ExecutorService
        ├─ submit(Callable)
        ├─ shutdown()
        └─ ScheduledExecutorService
              └─ schedule(...)
```

### Spring Framework (`org.springframework.core.task`)

```
TaskExecutor
  ├─ execute(Runnable)
  └─ AsyncTaskExecutor
        ├─ submit(Runnable) → Future
        ├─ submit(Callable) → Future
        └─ AsyncListenableTaskExecutor
              └─ submitListenable(...) (deprecated)
              └─ SchedulingTaskExecutor
```

### 문제점

```java
ExecutorService jdkExec = Executors.newVirtualThreadPerTaskExecutor();
// 이건 JDK 타입

AsyncTaskExecutor springExec = jdkExec;       // ❌ 컴파일 에러
// 타입 불일치
```

그대로는 Spring 의 `@Async`, MVC async 등에 꽂을 수 없습니다.

## 어댑터의 역할

```java
public class TaskExecutorAdapter implements AsyncListenableTaskExecutor {

    private final Executor concurrentExecutor;       // ← JDK Executor 보관
    private TaskDecorator taskDecorator;              // ← 후크용

    public TaskExecutorAdapter(Executor concurrentExecutor) {
        this.concurrentExecutor = concurrentExecutor;
    }

    public void execute(Runnable task) {
        Runnable decorated = (taskDecorator != null) 
            ? taskDecorator.decorate(task) 
            : task;
        concurrentExecutor.execute(decorated);
    }

    public Future<?> submit(Runnable task) {
        FutureTask<Object> future = new FutureTask<>(task, null);
        execute(future);
        return future;
    }

    public <T> Future<T> submit(Callable<T> task) {
        FutureTask<T> future = new FutureTask<>(task);
        execute(future);
        return future;
    }
    // ...
}
```

| 책임 | 설명 |
|---|---|
| **타입 변환** | JDK `Executor` → Spring `AsyncListenableTaskExecutor` 로 노출 |
| **메서드 보강** | JDK `Executor.execute()` 외에 `submit(Callable)`, `submitListenable` 등 Spring 메서드 추가 |
| **TaskDecorator 훅** | 작업 실행 전후로 후크를 끼워 컨텍스트 전파 가능 |
| **결과 래핑** | 내부 익스큐터에 `submit` 메서드가 없으면 `FutureTask` 로 감싸서 흉내 |

## 가장 큰 가치 — `TaskDecorator` 후크

가상 스레드는 호출자의 ThreadLocal/MDC/SecurityContext 가 **자동 전파되지 않습니다.** 새 스레드라서 빈 상태로 시작합니다.

```java
@Async
public void backgroundTask() {
    String userId = MDC.get("userId");   // null! 호출자의 MDC 가 안 넘어옴
    log.info("작업 처리 중");                // 로그에 userId 없음
}
```

`TaskDecorator` 로 호출자의 컨텍스트를 작업 시작 시점에 복원할 수 있습니다.

```java
@Bean
public AsyncTaskExecutor applicationTaskExecutor() {
    TaskExecutorAdapter adapter = new TaskExecutorAdapter(
        Executors.newVirtualThreadPerTaskExecutor());

    adapter.setTaskDecorator(runnable -> {
        // 호출 시점(submit 시점)에 호출자의 MDC 캡처
        Map<String, String> capturedMdc = MDC.getCopyOfContextMap();

        return () -> {
            // 실행 시점(가상 스레드 시작 시점)에 MDC 복원
            try {
                if (capturedMdc != null) {
                    MDC.setContextMap(capturedMdc);
                }
                runnable.run();
            } finally {
                MDC.clear();
            }
        };
    });

    return adapter;
}
```

이제:

```java
@RestController
public class MyController {
    @GetMapping("/work")
    public String work() {
        MDC.put("userId", "alice");      // 요청 처리 스레드의 MDC
        myService.backgroundTask();      // → @Async, 가상 스레드로 분기
        return "ok";
    }
}

@Service
public class MyService {
    @Async
    public void backgroundTask() {
        String userId = MDC.get("userId");   // "alice" — 전파됨!
        log.info("작업 처리 중");                // 로그에 userId=alice 포함
    }
}
```

이 후크를 끼울 자리는 **JDK Executor 를 그대로 빈으로 등록했다면 없습니다**. 어댑터의 진짜 가치가 여기 있음.

## 비슷한 후크들

`TaskDecorator` 로 자주 끼우는 것들:
- **MDC** (분산 트레이싱 ID, 사용자 ID)
- **Spring Security `SecurityContext`** (인증 정보)
- **트랜잭션 동기화 컨텍스트**
- **요청 스코프 빈** (RequestContextHolder)
- **사용자 정의 ThreadLocal**

```java
adapter.setTaskDecorator(runnable -> {
    SecurityContext ctx = SecurityContextHolder.getContext();
    return () -> {
        SecurityContextHolder.setContext(ctx);
        try { runnable.run(); }
        finally { SecurityContextHolder.clearContext(); }
    };
});
```

## Spring Framework 6.1+ 의 대안 — `SimpleAsyncTaskExecutor`

Spring Framework 6.1 부터 `SimpleAsyncTaskExecutor` 가 **가상 스레드를 1급으로 지원**합니다.

```java
@Bean
public AsyncTaskExecutor applicationTaskExecutor() {
    SimpleAsyncTaskExecutor exec = new SimpleAsyncTaskExecutor();
    exec.setVirtualThreads(true);                 // ← 가상 스레드 모드
    exec.setThreadNamePrefix("vt-async-");
    exec.setConcurrencyLimit(100);                // 동시성 제한
    exec.setTaskTerminationTimeout(5000);
    return exec;
}
```

이게 Spring Boot 자동 구성이 가상 스레드 모드에서 사용하는 방식입니다.

| 비교 | `TaskExecutorAdapter + Executors.newVirtualThreadPerTaskExecutor()` | `SimpleAsyncTaskExecutor` (6.1+) |
|---|---|---|
| 가상 스레드 spawn | ✅ | ✅ |
| `TaskDecorator` 지원 | ✅ | ✅ |
| 스레드 이름 prefix | ❌ (JDK 익스큐터가 결정) | ✅ |
| concurrencyLimit | ❌ | ✅ |
| taskTerminationTimeout | ❌ | ✅ |
| Spring 통합도 | 어댑터를 거침 | 1급 시민 |

→ Spring 6.1+ 환경이라면 `SimpleAsyncTaskExecutor` 가 더 현대적이고 옵션이 풍부합니다.

## 그럼 `TaskExecutorAdapter` 는 언제 쓰나

| 시나리오 | 추천 |
|---|---|
| 새 코드 (Spring 6.1+) | `SimpleAsyncTaskExecutor.setVirtualThreads(true)` |
| 새 코드 + Spring Boot | `spring.threads.virtual.enabled=true` 만 |
| 외부에서 받은 `ExecutorService` 를 Spring 에 끼워야 할 때 | `TaskExecutorAdapter` |
| 책/예제에서 어댑터 패턴 시연 | `TaskExecutorAdapter` |
| 가상 스레드 외 다른 JDK 익스큐터 (예: `ForkJoinPool`) 를 Spring 에 노출 | `TaskExecutorAdapter` |

## 정리 — 어댑터의 본질

```
  JDK 측                Spring 측
  ─────────             ──────────────────
  Executor    ─────→    AsyncTaskExecutor
              어댑터
              (+ TaskDecorator 후크)
```

`TaskExecutorAdapter` 는:
- **타입 호환**: JDK `Executor` 객체를 Spring 자리에 끼워넣을 수 있게
- **기능 보강**: Spring 의 `submit(Callable)`, `submitListenable` 같은 메서드 추가
- **확장 포인트**: `TaskDecorator` 로 컨텍스트 전파 후크 제공

## 한 줄 요약

> **"JDK 의 `Executor` 객체를 Spring 의 `AsyncTaskExecutor` 자리에 끼워 넣고, 그 김에 컨텍스트 전파 후크(`TaskDecorator`)를 추가해 주는 어댑터.
>  Spring 6.1+ 에서는 `SimpleAsyncTaskExecutor.setVirtualThreads(true)` 가 더 현대적인 대안."**

## 끝

이 시리즈의 마지막 문서입니다. 처음으로 돌아가려면 [00-README.md](./00-README.md).
