# 01 — 자동 구성이 어떻게 가상 스레드 빈을 등록하는가

## 답할 질문

> `application.yml`에 `spring.threads.virtual.enabled: true` 한 줄을 적었을 뿐인데,
> 어떻게 모든 `@Async` 메서드가 가상 스레드 위에서 실행되는가?

## 한 줄 답

`Threading` enum이 그 프로퍼티를 읽고, `@ConditionalOnThreading`이 그 결과로
**같은 빈 이름의 두 `@Bean` 메서드 중 하나만** 등록되도록 분기시킨다.

## 등장인물 5명

| 이름 | 역할 |
|---|---|
| `TaskExecutionAutoConfiguration` | 진입점. 직접 빈을 만들지 않고 4개 inner Configuration을 `@Import` |
| `TaskExecutorConfiguration` | 실제 `applicationTaskExecutor` 빈을 만드는 곳 |
| `SimpleAsyncTaskExecutorBuilderConfiguration` | `virtualThreads(true)`를 호출하는 빌더 제공자 |
| `Threading` (enum) | 프로퍼티 + JDK 버전을 검사하는 단일 책임 객체 |
| `@ConditionalOnThreading` / `OnThreadingCondition` | 빈 등록 시점에 enum의 결과를 평가하는 컨디션 |

---

## 흐름 — 위에서 아래로 따라가기

### 1. 진입점은 빈을 직접 만들지 않는다

```java
@ConditionalOnClass(ThreadPoolTaskExecutor.class)
@AutoConfiguration
@EnableConfigurationProperties(TaskExecutionProperties.class)
@Import({
    TaskExecutorConfigurations.ThreadPoolTaskExecutorBuilderConfiguration.class,
    TaskExecutorConfigurations.TaskExecutorBuilderConfiguration.class,
    TaskExecutorConfigurations.SimpleAsyncTaskExecutorBuilderConfiguration.class,
    TaskExecutorConfigurations.TaskExecutorConfiguration.class
})
public class TaskExecutionAutoConfiguration {
    public static final String APPLICATION_TASK_EXECUTOR_BEAN_NAME = "applicationTaskExecutor";
}
```

### 왜 이렇게 갈래를 쳤는가?

빈을 만드는 책임을 4개로 쪼갠 데에는 이유가 있다.

- **빌더와 빈을 분리**: 빌더(`SimpleAsyncTaskExecutorBuilder`)는 사용자도 주입받아 쓸 수 있도록 별도 빈으로 노출. 만약 자동 구성이 빌더 없이 바로 빈만 만들었다면, 사용자 정의 시 자동 구성 로직을 통째로 복사해야 한다.
- **`@ConditionalOnMissingBean(Executor.class)` 영향 범위 분리**: 이 컨디션은 `TaskExecutorConfiguration`에만 붙어 있다. 빌더 클래스에는 없다. 즉 사용자가 자신의 `Executor`를 등록해도 **빌더는 여전히 사용 가능**. 사용자가 자동 구성을 우회하면서도 빌더 편의성은 유지할 수 있다.

```java
// 사용자 빈을 등록해 자동 구성을 끄지만, 빌더는 활용
@Bean
public Executor myExecutor(SimpleAsyncTaskExecutorBuilder builder) {
    return builder.threadNamePrefix("custom-").build();   // 빌더는 살아있음
}
```

---

### 2. `Threading` enum — 프로퍼티 + JDK 버전 둘 다 검사

```java
public enum Threading {

    PLATFORM {
        @Override
        public boolean isActive(Environment environment) {
            return !VIRTUAL.isActive(environment);    // VIRTUAL의 부정
        }
    },
    VIRTUAL {
        @Override
        public boolean isActive(Environment environment) {
            return environment.getProperty("spring.threads.virtual.enabled", boolean.class, false)
                && JavaVersion.getJavaVersion().isEqualOrNewerThan(JavaVersion.TWENTY_ONE);
        }
    };

    public abstract boolean isActive(Environment environment);
}
```

### 왜 enum인가? `boolean` 하나면 안 되는가?

- **상호 배타성 보장**: `PLATFORM = !VIRTUAL`로 정의되어 둘이 동시에 true가 될 수 없다. 컨디션 하나가 true면 다른 하나는 자동으로 false. 빈 정의 충돌이 원천 차단된다.
- **확장 가능성**: 미래에 `STRUCTURED` 같은 새로운 동시성 모드가 추가되면 enum 값만 추가하면 된다. boolean 플래그였다면 어노테이션을 새로 만들어야 한다.

### 왜 JDK 버전을 함께 검사하는가?

- 사용자가 Java 17 환경에서 옵션을 켜도 자동으로 `PLATFORM`으로 동작. 부팅 실패 대신 안전한 fallback.
- 즉 **"옵션을 켰는데 가상 스레드가 안 돌아간다"는 진단이 명확**해진다. 컨디션 리포트에 "Threading.VIRTUAL did not find VIRTUAL" 한 줄로 원인이 드러남.

---

### 3. 어노테이션은 데이터 컨테이너, 판정은 별도 클래스

```java
@Conditional(OnThreadingCondition.class)    // 실제 판정 로직 위임
public @interface ConditionalOnThreading {
    Threading value();
}
```

```java
class OnThreadingCondition extends SpringBootCondition {

    public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
        Threading threading = (Threading) metadata
            .getAnnotationAttributes(ConditionalOnThreading.class.getName())
            .get("value");
        return threading.isActive(context.getEnvironment())
            ? ConditionOutcome.match(...)
            : ConditionOutcome.noMatch(...);
    }
}
```

### 왜 어노테이션과 판정 로직을 분리했는가?

스프링의 모든 `@Conditional*`이 따르는 패턴이다.

- **어노테이션은 메타데이터일 뿐**: 평가 시점에 attribute만 꺼낼 수 있게 해주면 됨
- **판정은 `Condition` 인터페이스 구현체가**: `Environment`, `BeanFactory` 등 컨텍스트 접근 가능
- **테스트 용이성**: `OnThreadingCondition`을 직접 인스턴스화해 단위 테스트 가능

---

### 4. 빈 분기 등록 — 트릭의 핵심

```java
@Configuration(proxyBeanMethods = false)
@ConditionalOnMissingBean(Executor.class)
static class TaskExecutorConfiguration {

    @Bean(name = { "applicationTaskExecutor", "taskExecutor" })
    @ConditionalOnThreading(Threading.VIRTUAL)
    SimpleAsyncTaskExecutor applicationTaskExecutorVirtualThreads(SimpleAsyncTaskExecutorBuilder builder) {
        return builder.build();
    }

    @Lazy
    @Bean(name = { "applicationTaskExecutor", "taskExecutor" })
    @ConditionalOnThreading(Threading.PLATFORM)
    ThreadPoolTaskExecutor applicationTaskExecutor(...) { ... }
}
```

### 트릭의 핵심 — 같은 빈 이름에 두 메서드

같은 빈 이름(`applicationTaskExecutor`)에 두 `@Bean` 메서드를 정의하고,
컨디션이 정확히 하나만 통과하도록 만든다.

| 메서드 | 컨디션 | 반환 타입 | 활성화 시 |
|---|---|---|---|
| `applicationTaskExecutorVirtualThreads` | `Threading.VIRTUAL` | `SimpleAsyncTaskExecutor` | 가상 스레드 모드 |
| `applicationTaskExecutor` | `Threading.PLATFORM` | `ThreadPoolTaskExecutor` | 풀 모드 |

`Threading.PLATFORM = !VIRTUAL`이므로 둘은 절대 동시에 통과하지 않는다.
**한 빈 이름에 정확히 한 인스턴스만** 만들어진다.

### 왜 `@Lazy`가 플랫폼 쪽에만 붙어 있는가?

- `ThreadPoolTaskExecutor`는 `initialize()`에서 코어 스레드를 미리 생성한다 → 부팅 비용
- 가상 스레드는 풀이 없어 인스턴스 생성 자체가 매우 가벼움 → `@Lazy` 불필요

이런 디테일이 자동 구성 코드 곳곳에 숨어 있다.

### 왜 빈 이름이 두 개인가? `taskExecutor`는 왜 별칭?

`@Async`는 기본적으로 빈 이름 `taskExecutor`를 찾는다 (Spring Framework의 약속).
`applicationTaskExecutor`는 Spring Boot가 추가한 의미적 이름.
둘 다 같은 인스턴스를 가리키도록 별칭 처리해서 두 세계가 충돌하지 않게 한다.

---

### 5. `virtualThreads(true)`는 빌더에서 호출된다

```java
@Bean
@ConditionalOnMissingBean
@ConditionalOnThreading(Threading.PLATFORM)
SimpleAsyncTaskExecutorBuilder simpleAsyncTaskExecutorBuilder() {
    return builder();                           // 평범한 빌더
}

@Bean(name = "simpleAsyncTaskExecutorBuilder")
@ConditionalOnMissingBean
@ConditionalOnThreading(Threading.VIRTUAL)
SimpleAsyncTaskExecutorBuilder simpleAsyncTaskExecutorBuilderVirtualThreads() {
    SimpleAsyncTaskExecutorBuilder builder = builder();
    return builder.virtualThreads(true);        // ← 여기서 가상 스레드 ON
}
```

빌더 자체도 같은 분기 패턴을 쓴다.
`virtualThreads(true)`가 호출되면 최종 `SimpleAsyncTaskExecutor`는
`Thread.ofVirtual().factory()`로 만든 `ThreadFactory`를 사용해
매 작업마다 새 가상 스레드를 띄운다.

---

## 어노테이션 평가 순서 — 빠른 것부터

스프링은 컨디션을 비용 순서로 평가한다. 가벼운 것 먼저, 무거운 것 나중.

| 순서 | 어노테이션 | 평가 비용 | 검사 대상 |
|---|---|---|---|
| 1 | `@ConditionalOnClass` | 거의 0 | 클래스로더에 클래스 자체 존재 |
| 2 | `@ConditionalOnMissingBean` | 보통 | `BeanFactory` 메타데이터 |
| 3 | `@ConditionalOnThreading` | 작음 | `Environment` 프로퍼티 + `JavaVersion` |

### 왜 비용 순서로 평가하는가?

부팅 시간 최적화. `@ConditionalOnClass`가 실패하면 그 자동 구성에 붙은
다른 무거운 컨디션은 **평가조차 하지 않는다**. 자동 구성 후보가 수백 개인
앱에서 이 차이가 유의미하다.

---

## 전체 흐름 요약

```
application.yml: spring.threads.virtual.enabled=true (Java 21+)
  │
  ▼
부트 시작 → AutoConfiguration 후보 스캔
  │
  ▼
TaskExecutionAutoConfiguration
  ├─ @ConditionalOnClass(ThreadPoolTaskExecutor) → 통과
  └─ @Import 4개 inner Configuration 처리
        │
        ▼
   ① SimpleAsyncTaskExecutorBuilderConfiguration
        ├─ simpleAsyncTaskExecutorBuilder()  [PLATFORM] → 스킵
        └─ simpleAsyncTaskExecutorBuilderVirtualThreads()  [VIRTUAL]
              └─ builder.virtualThreads(true) 호출 → 빌더 빈 등록
        │
        ▼
   ② TaskExecutorConfiguration
        ├─ @ConditionalOnMissingBean(Executor.class) → 사용자 빈 0개 → 통과
        ├─ applicationTaskExecutorVirtualThreads()  [VIRTUAL]
        │     └─ 빌더로 SimpleAsyncTaskExecutor 생성
        │     └─ "applicationTaskExecutor", "taskExecutor" 두 이름으로 등록
        └─ applicationTaskExecutor()  [PLATFORM] → 스킵
  │
  ▼
@Async, MVC async, JPA bootstrap, GraphQL 등이 모두
"applicationTaskExecutor" 또는 "taskExecutor" 조회 → 같은 가상 스레드 Executor 사용
```

## 다음 문서

- 사용자가 빈을 등록하면 왜 위 흐름이 멈추는지 → [02-disabling-autoconfig.md](02-disabling-autoconfig.md)
