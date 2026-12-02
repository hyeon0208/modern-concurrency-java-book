# 04 — `@Async`와 `@Scheduled` 자동 구성 비교

## 답할 질문

> `@Async`처럼 `@Scheduled`도 Executor를 바꿀 수 있는가?
> 사용자 빈으로 자동 구성을 끄는 방법, 가상 스레드 적용 방법, 우회 경로는?

## 한 줄 답

거의 데칼코마니다. **빈 타입과 자동 구성 클래스가 다를 뿐**, 분기 패턴
(`@ConditionalOnThreading` + `@ConditionalOnMissingBean`)은 동일하다.
다만 스케줄러는 **`@EnableScheduling` 추가 컨디션**과 **`@Scheduled(scheduler="...")`
메서드별 라우팅** 두 가지가 더 있다.

---

## 한눈에 비교표

| | `@Async` (Executor) | `@Scheduled` (Scheduler) |
|---|---|---|
| 자동 구성 클래스 | `TaskExecutionAutoConfiguration` | `TaskSchedulingAutoConfiguration` |
| 만드는 빈 이름 | `applicationTaskExecutor` (`taskExecutor`) | `taskScheduler` |
| 빈 타입 (가상) | `SimpleAsyncTaskExecutor` | `SimpleAsyncTaskScheduler` |
| 빈 타입 (플랫폼) | `ThreadPoolTaskExecutor` | `ThreadPoolTaskScheduler` |
| 자동 구성 OFF 트리거 | `@ConditionalOnMissingBean(Executor.class)` | `@ConditionalOnMissingBean({TaskScheduler, ScheduledExecutorService})` |
| 추가 활성 조건 | 없음 | `@EnableScheduling` 필요 |
| 프로퍼티 네임스페이스 | `spring.task.execution.*` | `spring.task.scheduling.*` |
| 메서드별 라우팅 | `@Async("beanName")` | `@Scheduled(scheduler = "beanName")` |

---

## 분기 코드는 거의 똑같다

스케줄러 자동 구성의 핵심 (3.3.5 `TaskSchedulingConfigurations`):

```java
@Configuration(proxyBeanMethods = false)
@ConditionalOnBean(name = TaskManagementConfigUtils.SCHEDULED_ANNOTATION_PROCESSOR_BEAN_NAME)
@ConditionalOnMissingBean({ TaskScheduler.class, ScheduledExecutorService.class })
static class TaskSchedulerConfiguration {

    @Bean(name = "taskScheduler")
    @ConditionalOnThreading(Threading.VIRTUAL)
    SimpleAsyncTaskScheduler taskSchedulerVirtualThreads(SimpleAsyncTaskSchedulerBuilder builder) {
        return builder.build();
    }

    @Bean
    @ConditionalOnThreading(Threading.PLATFORM)
    ThreadPoolTaskScheduler taskScheduler(...) { ... }
}
```

같은 `Threading` enum, 같은 `@ConditionalOnThreading`, 같은 빌더 분기.
**`spring.threads.virtual.enabled` 한 줄을 두 자동 구성이 공유**한다.

---

## 차이점 1 — `@EnableScheduling` 추가 컨디션

```java
@ConditionalOnBean(name = TaskManagementConfigUtils.SCHEDULED_ANNOTATION_PROCESSOR_BEAN_NAME)
```

이 컨디션은 컨테이너에 `org.springframework.context.annotation.internalScheduledAnnotationProcessor`
라는 빈이 있어야 통과한다. 이 빈은 **`@EnableScheduling`이 한 곳이라도 활성화될 때만 등록**된다.

### 왜 이런 추가 검사가 필요한가

자동 구성 부담을 줄이는 패턴이다.

- `@Scheduled`를 안 쓰는 앱(예: 단순 REST 서버)은 스케줄러 빈이 필요 없다
- 그래도 자동 구성이 항상 `taskScheduler`를 만들면 부팅 비용 + 스레드 풀 메모리 낭비
- 따라서 **사용 의지(`@EnableScheduling`)** 가 있을 때만 자동 구성 활성

`@Async`는 이런 검사가 없다. 왜? `applicationTaskExecutor`는
MVC async, JPA bootstrap 등 `@EnableAsync` 없이도 사용되는 곳이 많아서
"의지 표명" 없이도 항상 등록할 가치가 있다.

### 실수 사례

```java
@SpringBootApplication
public class App {
    public static void main(String[] args) { SpringApplication.run(App.class, args); }
}

@Service
class JobsRunner {
    @Scheduled(fixedRate = 1000)
    public void heartbeat() { ... }     // 동작 안 함!
}
```

`@EnableScheduling`이 없어서 `@Scheduled`가 무시된다.
이때 부트 로그에는 `TaskSchedulerConfiguration`이 negative match로 찍히고
이유는 "did not find any beans of type ScheduledAnnotationBeanPostProcessor"이다.

**해결**:

```java
@SpringBootApplication
@EnableScheduling
public class App { ... }
```

또는 별도 `@Configuration`에 `@EnableScheduling`만 붙여도 됨.

---

## 차이점 2 — OFF 트리거 빈 타입이 다르다

| `@Async` | `@Scheduled` |
|---|---|
| `Executor` 또는 자손 1개라도 등록 시 OFF | `TaskScheduler` 또는 `ScheduledExecutorService` 1개라도 등록 시 OFF |

### 의미

- `@Bean public Executor x()` → Async 자동 구성만 OFF, Scheduler 자동 구성은 그대로
- `@Bean public TaskScheduler x()` → Scheduler 자동 구성만 OFF, Async는 그대로
- `@Bean public ScheduledExecutorService x()` → **두 자동 구성 모두 OFF**
  (이 타입은 `Executor`도 상속하고 `TaskScheduler` 검사에도 카운트되기 때문)

### `ScheduledExecutorService`의 함정

```java
@Bean
public ScheduledExecutorService myScheduler() {
    return Executors.newScheduledThreadPool(4);
}
```

이 한 줄로:
- `applicationTaskExecutor` 자동 구성 OFF (Executor 자손이라서)
- `taskScheduler` 자동 구성 OFF (ScheduledExecutorService라서)

→ `@Async`는 `SimpleAsyncTaskExecutor` fallback,
`@Scheduled`는 사용자 빈 사용. 의도하지 않은 범위까지 영향.

**대안**: `ScheduledExecutorService` 대신 `TaskScheduler`를 등록.

```java
@Bean
public TaskScheduler myScheduler() {
    ThreadPoolTaskScheduler s = new ThreadPoolTaskScheduler();
    s.setPoolSize(4);
    s.initialize();
    return s;
}
```

이러면 `@Async` 영역은 영향 없음.

---

## 차이점 3 — 메서드별 라우팅 (Spring 6.1+)

`@Scheduled`만의 강력한 기능. `@Async`도 빈 이름을 지정할 수 있지만
스케줄러 쪽이 더 유연하다.

```java
@Configuration
@EnableScheduling
public class MultiSchedulerConfig {

    @Bean("ioScheduler")
    public TaskScheduler ioScheduler() {
        SimpleAsyncTaskScheduler s = new SimpleAsyncTaskScheduler();
        s.setVirtualThreads(true);                     // I/O 작업: 가상 스레드
        s.setThreadNamePrefix("io-sched-");
        return s;
    }

    @Bean("cpuScheduler")
    public TaskScheduler cpuScheduler() {
        ThreadPoolTaskScheduler s = new ThreadPoolTaskScheduler();
        s.setPoolSize(Runtime.getRuntime().availableProcessors());
        s.setThreadNamePrefix("cpu-sched-");           // CPU 작업: 플랫폼 풀
        s.initialize();
        return s;
    }
}

@Component
class JobsRunner {

    @Scheduled(fixedRate = 1000, scheduler = "ioScheduler")
    public void pollExternalApi() { ... }              // 가상 스레드

    @Scheduled(fixedRate = 60000, scheduler = "cpuScheduler")
    public void runHeavyComputation() { ... }          // 플랫폼 풀
}
```

### 왜 메서드별 라우팅이 필요한가

워크로드 성격이 다르면 다른 Executor가 적합하다.

- **I/O bound**: 외부 API 폴링, DB 쿼리 — 가상 스레드 (블로킹 동안 캐리어 스레드 양보)
- **CPU bound**: 암호화 연산, 이미지 처리 — 고정 풀 플랫폼 스레드 (컨텍스트 스위칭 최소화)
- **혼재**: 가상 스레드 1세트와 플랫폼 풀 1세트를 두고 메서드별로 할당

`@Scheduled(scheduler="...")`는 이걸 한 어노테이션으로 해결한다.

### `@Async("beanName")`의 라우팅과 차이점

`@Async`도 빈 이름 지정 가능:

```java
@Async("ioExecutor")
public CompletableFuture<Data> fetch() { ... }
```

차이는 디폴트 동작이다.
- `@Async`: 디폴트는 `taskExecutor` 빈. `applicationTaskExecutor`가 그 자리를 차지.
- `@Scheduled`: 디폴트는 `taskScheduler` 빈. 메서드마다 명시적 선택은 추가 옵션.

---

## 사용자 빈으로 가상 스레드 스케줄러 만들기

### 패턴 1 — `@Profile`로 분기 (c07 패턴)

```java
@Configuration
@EnableScheduling
@Profile("scheduler-virtual")
public class SchedulerVirtualConfig {

    @Bean
    public TaskScheduler taskScheduler() {
        SimpleAsyncTaskScheduler s = new SimpleAsyncTaskScheduler();
        s.setVirtualThreads(true);
        s.setThreadNamePrefix("vt-sched-");
        return s;
    }
}
```

### 패턴 2 — 빌더 활용 (자동 구성 디테일 그대로)

```java
@Bean
public TaskScheduler taskScheduler(SimpleAsyncTaskSchedulerBuilder builder) {
    // 빌더에는 이미 virtualThreads(true)가 적용되어 있음
    return builder.threadNamePrefix("custom-sched-").build();
}
```

### 패턴 3 — Customizer만 등록 (자동 구성 살아있음)

```java
@Bean
SimpleAsyncTaskSchedulerCustomizer mySchedCustomizer() {
    return scheduler -> scheduler.setThreadNamePrefix("custom-sched-");
}
```

이 경우 자동 구성은 ON 상태로 두고 후처리만 추가. 가장 가벼운 우회.

---

## `SchedulingConfigurer` — 가장 강력한 확장 포인트

```java
@Configuration
@EnableScheduling
public class SchedulingTuner implements SchedulingConfigurer {

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        SimpleAsyncTaskScheduler scheduler = new SimpleAsyncTaskScheduler();
        scheduler.setVirtualThreads(true);
        scheduler.setConcurrencyLimit(100);
        registrar.setTaskScheduler(scheduler);
    }
}
```

### 주의 — 자동 구성과의 묘한 공존

`SchedulingConfigurer` 빈을 등록해도 `@ConditionalOnMissingBean({TaskScheduler, ScheduledExecutorService})`
컨디션과 무관 (`SchedulingConfigurer`는 두 타입이 아니다).
즉 자동 구성된 `taskScheduler` 빈이 그대로 등록되고,
`@Scheduled` 메서드만 `SchedulingConfigurer`가 지정한 다른 스케줄러 사용.

같은 앱에 두 개의 `TaskScheduler`가 공존하는 묘한 상태가 된다.
이걸 의도하지 않았다면 둘 중 하나를 택하는 게 좋다.

---

## 한 줄 비교 정리

> `@Async`는 **`Executor` 타입 빈 한 마리**가 `taskExecutor`/`applicationTaskExecutor`
> 자리를 차지하면 자동 구성이 꺼지고, `@Scheduled`는 **`TaskScheduler` 또는
> `ScheduledExecutorService` 빈**이 등록되면 자동 구성이 꺼진다.
> 두 자동 구성은 독립이라 한쪽만 OFF 시키는 것도 가능하고,
> `spring.threads.virtual.enabled` 한 줄은 **양쪽 모두에 동시 적용**된다.

## 정리

1. 분기 패턴은 데칼코마니 — `@ConditionalOnThreading` + `@ConditionalOnMissingBean`
2. 스케줄러는 `@EnableScheduling` 추가 컨디션 필요
3. OFF 트리거 빈 타입이 다름 — `Executor` vs `TaskScheduler`/`ScheduledExecutorService`
4. `ScheduledExecutorService` 등록은 두 자동 구성을 동시에 끄므로 주의
5. `@Scheduled(scheduler="...")` 메서드별 라우팅은 워크로드별 Executor 분리에 유용
6. 빌더, Customizer, `SchedulingConfigurer` 세 가지 우회 경로

## 함께 보기

- 자동 구성 흐름의 일반론 → [01-autoconfig-flow.md](01-autoconfig-flow.md)
- `Executor` 빈 등록 시 OFF 메커니즘 자세히 → [02-disabling-autoconfig.md](02-disabling-autoconfig.md)
- 직접 실험 가이드 → [../test.md](../test.md)
