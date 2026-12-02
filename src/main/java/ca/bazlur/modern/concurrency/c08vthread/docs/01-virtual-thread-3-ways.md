# 가상 스레드를 켜는 3가지 방법

Spring Boot에서 가상 스레드를 켜는 방법은 크게 세 가지입니다. 각각이 **무엇을, 어디까지** 바꾸는지가 다릅니다.

## 한눈에 비교

| 방식 | 한 줄 정의 | 적용 범위 | 코드 위치 |
|---|---|---|---|
| `spring.threads.virtual.enabled=true` | "Spring Boot가 알아서 다 바꿔라" 광역 스위치 | Tomcat + `@Async` + `@Scheduled` + Kafka/JMS … | `application.yml` |
| `applicationTaskExecutor` 빈 등록 | 비동기 태스크 익스큐터만 직접 교체 | `@Async`, MVC 비동기 | `VirtualThreadConfig.java` |
| `TomcatProtocolHandlerCustomizer` | Tomcat 워커 익스큐터만 교체 | HTTP 요청 처리 | `TomcatConfig.java` |

---

## 1. 프로퍼티 방식 — 광역 스위치

```yaml
spring:
  threads:
    virtual:
      enabled: true
```

### 무엇을 하는가
Spring Boot 자동 구성에 "가상 스레드 모드 ON" 신호를 보냅니다. Boot 자동 구성 클래스 여러 개가 이 플래그를 읽고 **자기 영역의 익스큐터를 가상 스레드용으로** 교체합니다.

### 어디에 적용되는가

| 영역 | 자동 구성 클래스 | 결과 |
|---|---|---|
| Web 서버 워커 | `TomcatVirtualThreadsWebServerFactoryCustomizer` | HTTP 요청 처리 → 가상 스레드 |
| `@Async` | `TaskExecutionAutoConfiguration` | `applicationTaskExecutor` → 가상 스레드 |
| `@Scheduled` | `TaskSchedulingAutoConfiguration` | `taskScheduler` → 가상 스레드 |
| Kafka, RabbitMQ 등 | 각 메시징 자동 구성 | 리스너 컨테이너 → 가상 스레드 |

### 검증 예시

```java
@RestController
public class HelloController {
    @GetMapping("/hello")
    public String hello() {
        System.out.println(Thread.currentThread());
        // 출력: VirtualThread[#94]/runnable@ForkJoinPool-1-worker-3
        return "Hello";
    }
}
```

### 장점
- 한 줄로 표준적인 영역을 모두 커버
- 모드 전환이 코드 변경 없이 가능 (프로퍼티만 토글)
- 의도가 명확

### 한계
- **세부 튜닝 불가**: TaskDecorator(MDC, SecurityContext 전파), 스레드 이름 패턴, concurrency limit 등을 못 바꿈
- **모 아니면 도** 식이라 "특정 영역만 가상 스레드"는 어려움

### 언제 쓰면 좋은가
- "특별한 요구 없음. 그냥 전체적으로 가상 스레드면 충분"
- 새 프로젝트 시작, 마이그레이션 후반부

---

## 2. `applicationTaskExecutor` 빈 직접 등록

```java
@Configuration
public class VirtualThreadConfig {

    @Bean
    public AsyncTaskExecutor applicationTaskExecutor() {
        return new TaskExecutorAdapter(Executors.newVirtualThreadPerTaskExecutor());
    }
}
```

### 무엇을 하는가
`applicationTaskExecutor`라는 이름의 **빈 한 개**만 직접 만들어 등록합니다.

### 어디에 적용되는가
**이 빈을 사용하는 곳에만** 가상 스레드가 적용됩니다:
- `@Async` 메서드
- MVC 비동기 (`Callable`, `DeferredResult`)
- 명시적으로 이 빈을 주입해 쓰는 코드

### 무엇이 안 바뀌는가
- **Tomcat 요청 워커** → 그대로 플랫폼 스레드 (`http-nio-8080-exec-N`)
- **`@Scheduled`** → 그대로 플랫폼 스레드 (별도 `taskScheduler` 빈)
- **Kafka 리스너** → 그대로

### 예시 흐름

```java
@Service
public class RemoteApiService {
    @Async
    public CompletableFuture<String> fetchData() {
        System.out.println(Thread.currentThread());
        // 출력: VirtualThread[#XX]/...   ← VirtualThreadConfig 빈을 사용
        return CompletableFuture.completedFuture("done");
    }
}

@RestController
public class HelloController {
    @GetMapping("/hello")
    public String hello() {
        System.out.println(Thread.currentThread());
        // 출력: Thread[#33,http-nio-8080-exec-1,5,main]   ← 여전히 플랫폼 스레드!
        return "Hello";
    }
}
```

### 장점
- 익스큐터를 내가 통제 — `TaskDecorator`로 MDC, SecurityContext 전파 가능
- 다른 종류의 익스큐터(예: 풀 기반)로도 자유롭게 교체 가능
- `spring.threads.virtual.enabled` 같은 Boot 의존성 없이 순수 Spring Framework로도 동작

### 언제 쓰면 좋은가
- "비동기 태스크 영역만 가상 스레드로. HTTP는 그대로 두고 싶다"
- "익스큐터를 커스터마이즈(로깅, 컨텍스트 전파)해야 함"

---

## 3. `TomcatProtocolHandlerCustomizer` — HTTP 요청 처리만

```java
@Configuration
public class TomcatConfig {

    @Bean
    public TomcatProtocolHandlerCustomizer<?> virtualThreadExecutor() {
        return protocolHandler ->
            protocolHandler.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    }
}
```

### 무엇을 하는가
Tomcat이 띄울 때 워커(요청 처리) 익스큐터를 가상 스레드로 **교체**합니다.

### 어디에 적용되는가
- **HTTP 요청 처리 스레드만** (컨트롤러가 도는 그 스레드)

### 무엇이 안 바뀌는가
- `@Async` → 그대로
- `@Scheduled` → 그대로
- 메시징 리스너 → 그대로

### 예시 흐름

```java
@RestController
public class HelloController {
    @GetMapping("/hello")
    public String hello() {
        System.out.println(Thread.currentThread());
        // 출력: VirtualThread[#XX]/...   ← TomcatConfig 덕분
        return "Hello";
    }
}

@Service
public class RemoteApiService {
    @Async
    public CompletableFuture<String> fetchData() {
        System.out.println(Thread.currentThread());
        // 출력: Thread[#42,task-1,5,main]   ← 여전히 플랫폼 스레드 (Async 영역은 안 건드림)
        return CompletableFuture.completedFuture("done");
    }
}
```

### 장점
- 트래픽이 많은 **요청 경로만 먼저** 가상 스레드로 옮길 수 있음 (점진적 마이그레이션)
- `@Async`/스케줄링 정책은 그대로 유지

### 한계
- Tomcat 전용 (Jetty/Undertow는 별도 customizer 필요)

### 언제 쓰면 좋은가
- "HTTP 처리 경로만 먼저 실험. 나머지는 안전하게 둔다"

---

## 셋을 한 표로

| 영역 | 프로퍼티 | `VirtualThreadConfig` | `TomcatConfig` |
|---|---|---|---|
| HTTP 요청 처리 | ✅ | ❌ | ✅ |
| `@Async` | ✅ | ✅ | ❌ |
| `@Scheduled` | ✅ | ❌ | ❌ |
| Kafka/JMS | ✅ | ❌ | ❌ |

## 시나리오별 추천

| 목표 | 추천 방식 |
|---|---|
| 표준적으로 다 가상 스레드 | **프로퍼티만** |
| `@Async`만 가상 스레드 + 데코레이션 | **`VirtualThreadConfig`만** |
| HTTP만 먼저 실험 | **`TomcatConfig`만** |
| 전체는 프로퍼티 + `@Async`만 MDC 데코 | **프로퍼티 + `VirtualThreadConfig`** (자동 구성이 양보함 — 다음 문서 참고) |

## 다음에 읽을 것

세 방식이 동시에 활성화돼도 충돌이 안 나는 이유 → [02-auto-config-vs-user-bean.md](./02-auto-config-vs-user-bean.md)
