# `applicationTaskExecutor` 이름의 진실

## 흔한 오해

> "스프링의 비동기 프로그래밍은 항상 `applicationTaskExecutor` 라는 이름의 빈을 사용한다."

→ **부분적으로만 맞습니다.** Spring Boot 한정 이야기이고, Spring Framework 자체의 기본 이름은 다릅니다.

## 두 레이어의 이름이 다르다

```
Spring Framework (org.springframework.scheduling.annotation)
   └─ AsyncAnnotationBeanPostProcessor.DEFAULT_TASK_EXECUTOR_BEAN_NAME
        = "taskExecutor"                                    ← 프레임워크의 기본

Spring Boot (org.springframework.boot.autoconfigure.task)
   └─ TaskExecutionAutoConfiguration.APPLICATION_TASK_EXECUTOR_BEAN_NAME
        = "applicationTaskExecutor"                         ← Boot 의 기본
```

## Spring Boot 자동 구성은 두 이름을 한꺼번에 등록한다

```java
@Bean(name = {
    APPLICATION_TASK_EXECUTOR_BEAN_NAME,                          // "applicationTaskExecutor"
    AsyncAnnotationBeanPostProcessor.DEFAULT_TASK_EXECUTOR_BEAN_NAME // "taskExecutor"
})
@ConditionalOnMissingBean(Executor.class)
SimpleAsyncTaskExecutor applicationTaskExecutor(...) { ... }
```

→ **빈은 한 개. 호출 가능한 이름은 두 개.**

```java
@Autowired
@Qualifier("applicationTaskExecutor")
private Executor a;

@Autowired
@Qualifier("taskExecutor")
private Executor b;

// a == b   (같은 인스턴스)
```

이렇게 한 이유는 Spring Framework 의 `@Async` 가 폴백할 때 `"taskExecutor"` 이름을 찾기 때문에, **호환성을 위해 별칭으로 같이 박아둔** 것입니다.

## 풀 기반 모드와 가상 스레드 모드의 이름은 같다

`spring.threads.virtual.enabled` 플래그에 따라 자동 구성 분기가 다릅니다:

```java
@ConditionalOnThreading(Threading.PLATFORM)
static class TaskExecutorConfiguration {
    @Bean(name = { "applicationTaskExecutor", "taskExecutor" })
    @ConditionalOnMissingBean(Executor.class)
    ThreadPoolTaskExecutor applicationTaskExecutor(...) { ... }   // 풀 기반
}

@ConditionalOnThreading(Threading.VIRTUAL)
static class VirtualThreadTaskExecutorConfiguration {
    @Bean(name = { "applicationTaskExecutor", "taskExecutor" })
    @ConditionalOnMissingBean(Executor.class)
    SimpleAsyncTaskExecutor applicationTaskExecutor(...) { ... }  // 가상 스레드
}
```

| 모드 | 활성 조건 | 빈 이름 | 실제 타입 |
|---|---|---|---|
| 플랫폼 (기본) | 미설정 또는 `false` | `applicationTaskExecutor`, `taskExecutor` | `ThreadPoolTaskExecutor` |
| 가상 | `spring.threads.virtual.enabled=true` | `applicationTaskExecutor`, `taskExecutor` | `SimpleAsyncTaskExecutor` |

→ **이름은 고정, 타입은 가변.**

이게 의미하는 것:

```java
@Autowired
@Qualifier("applicationTaskExecutor")
private Executor executor;
```

이 코드는 **두 모드 모두에서 그대로 동작**합니다. 모드를 바꿔도 주입 코드는 손볼 필요 없음. **프로퍼티 한 줄로 구현이 바뀌어도 애플리케이션 코드는 그대로**라는 게 Boot 가 같은 이름을 유지하는 이유입니다.

## 검증 예시

```java
@Component
public class ExecutorTypeProbe {

    @Autowired
    @Qualifier("applicationTaskExecutor")
    private Executor executor;

    @PostConstruct
    void init() {
        System.out.println("type = " + executor.getClass().getSimpleName());
    }
}
```

| 프로퍼티 | 출력 |
|---|---|
| 미설정 | `type = ThreadPoolTaskExecutor` |
| `spring.threads.virtual.enabled=true` | `type = SimpleAsyncTaskExecutor` |

## `@Async` 가 익스큐터를 찾는 순서 — 이름은 4순위

자세한 흐름은 [03-bean-matching-rules.md](./03-bean-matching-rules.md) 의 탐색 순서를 참고하되, 핵심만 다시:

```
1. @Async("이름") 명시 → 그 이름
2. TaskExecutor 타입 단일 매칭
3. 단일 매칭 실패 시 이름 "taskExecutor" 로 폴백
4. Executor 타입 단일 매칭
5. 폴백 SimpleAsyncTaskExecutor (가상 스레드 NO)
```

여기서 흥미로운 점:
- 사용자가 등록한 빈 이름이 `myExecutor` 라도 → [2] 에서 **타입 매칭으로 잡힘**
- `applicationTaskExecutor` 라는 이름은 [3] 에서도 **직접 등장하지 않음** (`taskExecutor` 만 폴백 키)

→ Spring Framework 입장에서 `applicationTaskExecutor` 는 그냥 별칭일 뿐. 실제 탐색은 타입 매칭과 `taskExecutor` 이름에 의존.

## `AsyncConfigurer` — 이름 게임 자체를 우회하는 방법

이름 매칭 로직 자체를 건너뛰고 싶다면 `AsyncConfigurer` 를 구현하세요.

```java
@Configuration
@EnableAsync
public class AsyncConfig implements AsyncConfigurer {

    @Override
    public Executor getAsyncExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    @Override
    public AsyncUncaughtExceptionHandler getAsyncUncaughtExceptionHandler() {
        return (ex, method, params) -> {
            log.error("@Async 에러 in {}", method, ex);
        };
    }
}
```

이 경우 Spring 은 빈 탐색 단계를 **건너뛰고** 이 메서드를 직접 호출해 익스큐터를 가져갑니다. 빈 이름이 무엇이든, 다른 익스큐터 빈이 있든 무관.

## 다른 영역의 기본 빈 이름 정리

| 영역 | 기본 빈 이름 | 타입 |
|---|---|---|
| `@Async` (Framework 기준) | `taskExecutor` | `TaskExecutor`/`Executor` |
| `@Async` (Boot 자동 구성이 채워주는) | `applicationTaskExecutor` (= `taskExecutor` 별칭) | `AsyncTaskExecutor` |
| `@Scheduled` | `taskScheduler` | `TaskScheduler` |
| MVC `Callable`/`DeferredResult` | `mvcAsyncTaskExecutor` (없으면 `applicationTaskExecutor` 폴백) | `AsyncTaskExecutor` |
| WebFlux | `webFluxScheduler` 등 별도 | — |

→ "비동기 = `applicationTaskExecutor`" 는 **`@Async`/MVC 영역의 Boot 환경에서만** 통하는 단순화입니다.

## 사용자 빈을 만들 때의 주의

```java
@Bean
public AsyncTaskExecutor applicationTaskExecutor() {       // 이름 한 개만
    return new TaskExecutorAdapter(...);
}
```

이 빈은 이름이 `applicationTaskExecutor` 한 개만 있고, **`taskExecutor` 별칭은 자동으로 안 붙습니다.**

`@Async("taskExecutor")` 같은 명시적 이름 매칭에서는 이 빈을 못 찾을 수 있습니다. 별칭이 필요하면 명시:

```java
@Bean(name = {"applicationTaskExecutor", "taskExecutor"})
public AsyncTaskExecutor applicationTaskExecutor() {
    return new TaskExecutorAdapter(...);
}
```

## 한 줄 요약

> **"`applicationTaskExecutor` 는 Spring Boot 가 만든 이름이고, Spring Framework 의 기본은 `taskExecutor`.
>  Boot 자동 구성은 두 이름을 한 빈에 함께 박아두기 때문에 어느 쪽으로도 호출이 된다.
>  풀/가상 두 모드 모두 이름은 같고 타입만 바뀐다."**

## 다음에 읽을 것

빈이 등록되고 탐색되는 전체 라이프사이클 → [05-bean-lifecycle.md](./05-bean-lifecycle.md)
