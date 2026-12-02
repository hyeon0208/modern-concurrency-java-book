# 빈 매칭 규칙 — 타입 매칭의 함정

## 핵심 사실

Spring Boot 자동 구성의 가드 조건은 **이름이 아니라 타입** 기반입니다.

```java
@Bean(name = { "applicationTaskExecutor", "taskExecutor" })
@ConditionalOnMissingBean(Executor.class)              // ← 타입!
SimpleAsyncTaskExecutor applicationTaskExecutor(...) { ... }
```

`@ConditionalOnMissingBean(Executor.class)` 의 의미:
> **"컨테이너에 `Executor` 타입의 빈이 (이름이 뭐든) 하나라도 있으면, 나는 양보한다."**

## 왜 이게 함정이냐

직관적으로는 **이름 기반** 매칭일 거라고 생각하기 쉽습니다.

> "내가 만든 빈 이름은 `customExecutor` 야. 자동 구성이 만드는 건 `applicationTaskExecutor`. 이름이 다르니까 둘 다 등록되겠지?"

→ **틀린 가정입니다.** 이름이 달라도 **타입이 같으면 매칭**됩니다.

## 함정 시나리오 (실무에서 자주 발생)

```yaml
# application.yml
spring:
  threads:
    virtual:
      enabled: true        # 가상 스레드 켜고
```

```java
@Service
public class HeavyComputationService {

    // CPU 집중 작업 1개를 위해 풀 기반 익스큐터를 별도로 만들었다
    @Bean("cpuBoundExecutor")
    public Executor cpuBoundExecutor() {
        return new ThreadPoolTaskExecutor();   // ← Executor 타입의 사용자 빈!
    }

    @Async("cpuBoundExecutor")
    public void heavyJob() { ... }    // 이 메서드만 풀 쓰려고 한 의도
}

@Service
public class IoService {
    @Async                            // 기본 — 가상 스레드를 기대
    public void apiCall() { ... }
}
```

### 개발자의 의도
- `heavyJob()` → 풀 기반 (`cpuBoundExecutor`)
- `apiCall()` → 가상 스레드 (자동 구성의 `applicationTaskExecutor`)

### 실제 동작
1. 컨테이너에 `Executor` 타입 빈(`cpuBoundExecutor`)이 등록됨
2. `@ConditionalOnMissingBean(Executor.class)` → 매칭됨 → **자동 구성 양보**
3. **자동 구성의 `applicationTaskExecutor` (가상 스레드) 는 등록되지 않음**
4. `apiCall()` 의 `@Async`(이름 미지정) 가 익스큐터를 찾을 때 → 단일 매칭으로 `cpuBoundExecutor` 발견 → **풀 기반 사용**

### 결과
- `heavyJob()` → 풀 기반 ✅ (의도대로)
- `apiCall()` → **풀 기반 ❌** (가상 스레드 기대했는데 실제는 풀)
- 프로퍼티 `spring.threads.virtual.enabled=true` 는 **무력화됨**

## `@Async` 의 익스큐터 탐색 순서

`AsyncExecutionAspectSupport.determineAsyncExecutor()` 의 내부 로직:

```
[1] @Async("이름") 으로 명시했나?
        YES → 그 이름으로 BeanFactory 에서 찾음 → 끝
        NO  → 다음

[2] 컨테이너에서 TaskExecutor 타입 단일 매칭
        발견 → 그것 사용 → 끝
        여러 개 → 다음
        없음 → 다음

[3] 이름 "taskExecutor" 로 폴백
        발견 → 사용 → 끝
        없음 → 다음

[4] 컨테이너에서 Executor 타입 단일 매칭
        발견 → 사용 → 끝
        없음 → 다음

[5] 최종 폴백: SimpleAsyncTaskExecutor (가상 스레드 NO!)
        매번 새 플랫폼 스레드 생성 → 위험
```

위 함정 시나리오에서 `apiCall()` 의 흐름:
- [1] 이름 미지정 → 패스
- [2] `TaskExecutor` 타입 단일 매칭 시도
  - `cpuBoundExecutor` 의 타입은 `Executor` 인데, `ThreadPoolTaskExecutor` 는 `TaskExecutor` 의 하위 → 매칭됨
  - → **`cpuBoundExecutor` 채택 → 풀 기반 사용** ❌

## 어떻게 의도대로 동작시키나

### 해결책 1: 자동 구성 자리(`applicationTaskExecutor`)를 직접 채우기

```java
@Configuration
public class ExecutorConfig {

    // 자동 구성이 만들 자리를 사용자가 가상 스레드로 채워둔다
    @Bean(name = "applicationTaskExecutor")
    public AsyncTaskExecutor applicationTaskExecutor() {
        return new TaskExecutorAdapter(Executors.newVirtualThreadPerTaskExecutor());
    }

    // CPU 작업 전용은 별도 이름으로
    @Bean("cpuBoundExecutor")
    public Executor cpuBoundExecutor() {
        return new ThreadPoolTaskExecutor();
    }
}
```

```java
@Async                            // → applicationTaskExecutor → 가상 스레드 ✅
public void apiCall() { ... }

@Async("cpuBoundExecutor")        // → 명시한 이름 → 풀 ✅
public void heavyJob() { ... }
```

이제 자동 구성이 양보해도 사용자가 가상 스레드 빈을 직접 채워뒀으니 정상 동작.

### 해결책 2: 모든 `@Async` 메서드에 이름 명시

```java
@Async("ioExecutor")
public void apiCall() { ... }

@Async("cpuBoundExecutor")
public void heavyJob() { ... }
```

이름을 명시하면 [1] 단계에서 즉시 결정 → 다른 빈이 끼어들 여지 없음.

### 해결책 3: 자동 구성 자리는 비워두기

```java
// 풀 빈을 만들지 말고 ThreadPoolTaskExecutor 를 직접 인스턴스화해서 사용
@Service
public class HeavyComputationService {
    private final ExecutorService cpuPool = 
        Executors.newFixedThreadPool(8);

    public void heavyJob() {
        cpuPool.submit(() -> { ... });
    }
}
```

빈으로 등록하지 않으면 자동 구성이 양보하지 않음. 가상 스레드 자동 적용 유지.

## 다른 영역의 매칭 규칙

| 영역 | 자동 구성 가드 | 매칭 기준 |
|---|---|---|
| `applicationTaskExecutor` | `@ConditionalOnMissingBean(Executor.class)` | **타입** (Executor) |
| `taskScheduler` | `@ConditionalOnMissingBean(TaskScheduler.class)` | **타입** (TaskScheduler) |
| Tomcat customizer | (없음 — List 누적) | 해당 없음 |

`taskScheduler` 도 타입 기반이라 같은 함정이 발생할 수 있습니다. 사용자가 `TaskScheduler` 빈을 등록하면 자동 구성의 가상 스레드 스케줄러가 등록되지 않음.

## 정리

| 사용자 빈 | 자동 구성 동작 | `@Async` (기본) 결과 |
|---|---|---|
| 없음 | 가상 스레드 빈 등록 | **가상 스레드** ✅ |
| `applicationTaskExecutor` 이름의 가상 스레드 빈 | 양보 | **가상 스레드** (사용자 빈) ✅ |
| `applicationTaskExecutor` 이름의 풀 빈 | 양보 | 풀 기반 ❌ |
| `myExecutor` 이름의 풀 빈 (의도: 다른 메서드용) | 양보 | **풀 기반** ❌ (함정!) |
| `myExecutor` 이름의 풀 빈 + `applicationTaskExecutor` 이름의 가상 스레드 빈 | 양보 | 가상 스레드 (단일 매칭 X → 이름 폴백 → applicationTaskExecutor) |

## 한 줄 요약

> **"`Executor` 타입의 사용자 빈이 단 하나라도 등록되면, 그 빈이 무엇을 위해 만든 것이든 자동 구성 전체가 양보한다.
>  그래서 `spring.threads.virtual.enabled=true` 만 보고 `@Async` 가 가상 스레드로 돈다고 단정해선 안 된다."**

## 다음에 읽을 것

`applicationTaskExecutor` 이름의 정체와 `taskExecutor` 별칭 → [04-bean-naming.md](./04-bean-naming.md)
