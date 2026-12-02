# 03 — 가상 스레드는 어디까지 적용되는가

## 답할 질문

> `Executor` 빈을 등록해서 자동 구성이 꺼졌는데, 톰캣 워커 스레드는 여전히
> 가상 스레드로 동작한다. 왜 그런가? `spring.threads.virtual.enabled=true`는
> 정확히 어디에 영향을 미치는가?

## 한 줄 답

`spring.threads.virtual.enabled=true`는 **여러 자동 구성이 동시에 읽는 공유 플래그**.
`TaskExecutionAutoConfiguration`이 OFF되어도 다른 자동 구성들(톰캣, 스케줄러,
JMS, Kafka)은 **각자 독립적으로 같은 플래그를 보고** 가상 스레드를 적용한다.

---

## 자동 구성은 한 덩어리가 아니다

흔한 오해: "`spring.threads.virtual.enabled=true`를 켜면 Spring Boot 전체가
가상 스레드를 쓴다."

실제는: 그 프로퍼티를 **읽는 자동 구성이 7~8개 따로 있고, 각자 자기 영역에만
가상 스레드를 적용**한다. 서로 독립.

| 자동 구성 | 가상 스레드 적용 영역 | `Executor` 빈 등록 영향? |
|---|---|---|
| `TaskExecutionAutoConfiguration` | `applicationTaskExecutor` (Async, MVC async, JPA bootstrap) | **YES** — 영향받음 |
| `TaskSchedulingAutoConfiguration` | `taskScheduler` (`@Scheduled`) | NO |
| `TomcatWebServerFactoryCustomizerConfiguration` | 톰캣 워커 스레드 (HTTP 요청 처리) | NO |
| `JettyWebServerFactoryCustomizerConfiguration` | 제티 워커 | NO |
| `UndertowWebServerFactoryCustomizerConfiguration` | Undertow XNIO 워커 | NO |
| `RabbitAnnotationDrivenConfiguration` | `@RabbitListener` 컨테이너 | NO |
| `KafkaAnnotationDrivenConfiguration` | `@KafkaListener` | NO |
| `JmsAnnotationDrivenConfiguration` | `@JmsListener` | NO |

각 행이 **독립적으로 평가**된다.

---

## 왜 이렇게 분리되어 있는가

### 디자인 의도

각 영역은 **다른 라이브러리의 책임 범위**다.

- 톰캣 워커는 톰캣 라이브러리의 영역 → `Connector`/`Executor` 설정으로 제어
- `@Scheduled`는 Spring Framework의 `TaskScheduler`로 처리
- `@JmsListener`는 Spring JMS의 `DefaultMessageListenerContainer`로 처리

서로 다른 SPI를 쓰기 때문에 자동 구성도 각자 별도 클래스로 존재한다.
공유되는 건 **프로퍼티 키 한 줄**뿐.

### 그래서 얻는 것

- `applicationTaskExecutor`만 사용자가 오버라이드해도 톰캣은 그대로 가상 스레드
- 사용자 의도를 세밀하게 반영 가능 (전부냐 전무냐의 양자택일이 아님)
- 각 자동 구성이 독립 진화 가능 — 톰캣 통합이 바뀌어도 Async에 영향 없음

---

## 톰캣 가상 스레드 자동 구성 — 다른 메커니즘

`applicationTaskExecutor`는 **새 빈을 등록**하는 방식인 반면,
톰캣 워커 가상 스레드는 **기존 객체를 변형**하는 방식이다.

### 핵심 코드 (개념)

```java
@Configuration
@ConditionalOnClass(Tomcat.class)
class TomcatWebServerFactoryCustomizerConfiguration {

    @Bean
    @ConditionalOnThreading(Threading.VIRTUAL)
    TomcatVirtualThreadsWebServerFactoryCustomizer tomcatVirtualThreadsCustomizer() {
        return new TomcatVirtualThreadsWebServerFactoryCustomizer();
    }
}

class TomcatVirtualThreadsWebServerFactoryCustomizer
        implements WebServerFactoryCustomizer<ConfigurableTomcatWebServerFactory> {

    @Override
    public void customize(ConfigurableTomcatWebServerFactory factory) {
        factory.addProtocolHandlerCustomizers(handler -> {
            handler.setExecutor(new VirtualThreadExecutor("tomcat-handler-"));
        });
    }
}
```

### 사용자 `Executor` 빈 등록과 무관한 이유

이 customizer는 컨테이너에 등록된 `Executor` 빈을 보지 않는다.
**자체적으로 `VirtualThreadExecutor`를 만들어 톰캣 `ProtocolHandler`에 직접 주입**한다.
즉 사용자 `Executor` 빈은 검사 대상이 아니다.

### 결과

```java
@Bean
public Executor myPool() { return Executors.newFixedThreadPool(4); }
```

이 빈을 추가해도:
- `TaskExecutionAutoConfiguration` — OFF (Executor 빈 발견)
- 톰캣 customizer — **활성화** (`Threading.VIRTUAL`만 검사, 빈 검사 X)

그래서 HTTP 요청 처리는 가상 스레드, `@Async`는 플랫폼 스레드라는
혼재 상황이 발생.

---

## 검증 — 같은 요청에서 각 영역의 스레드 비교

`c08vthread.controller.VirtualThreadCheckController`의 `/vt-check` 엔드포인트는
이 분리를 한 화면에서 보여준다.

### 사용자 빈 등록 시 (`-Dspring.profiles.active=custom`)

```json
{
  "http":          { "isVirtual": true,  "toString": "VirtualThread[#42]/..." },
  "asyncResult":   { "isVirtual": false, "name": "SimpleAsyncTaskExecutor-1" },
  "customExecutor":{ "isVirtual": false, "name": "custom-platform--1" }
}
```

해석:
- `http.isVirtual=true` → 톰캣 가상 스레드 자동 구성은 **여전히 활성**
- `asyncResult.isVirtual=false` → `applicationTaskExecutor` 자동 구성은 OFF, `@Async`는 fallback
- `customExecutor.isVirtual=false` → 사용자가 만든 그 빈

세 영역이 **같은 요청 안에서 다른 결과**를 낸다는 게 핵심.
하나의 자동 구성이 전부를 결정하지 않는다는 직접적 증거.

---

## 자주 빠지는 함정 4가지

### 함정 1: "Executor 빈 등록하면 가상 스레드가 다 꺼진다"

**아니다.** `applicationTaskExecutor` 영역만 꺼진다.
톰캣, 스케줄러, JMS, Kafka는 그대로 가상 스레드 적용.

### 함정 2: "톰캣은 가상 스레드인데 `@Async`는 왜 플랫폼이지?"

`@Async`는 `applicationTaskExecutor`/`taskExecutor` 빈에 의존.
사용자 빈을 등록해 그 자동 구성을 껐기 때문이다.
**해결**: 사용자 빈 이름을 `applicationTaskExecutor`로 짓고 가상 스레드 사용,
또는 빌더를 주입받아 `virtualThreads(true)` 적용.

### 함정 3: "프로퍼티만 켜면 모든 곳이 자동으로 가상 스레드"

대부분은 맞지만 **사용자가 등록한 일반 풀 빈은 그대로 플랫폼**이다.
`spring.threads.virtual.enabled`는 자동 구성에만 영향, 사용자 코드는 그대로.

### 함정 4: "Executor 인터페이스만 검사하니 ScheduledExecutorService는 별개?"

`ScheduledExecutorService`도 `Executor`를 상속하므로 `applicationTaskExecutor`
자동 구성을 끈다.
**그러나** `TaskSchedulingAutoConfiguration`은 별도로 `TaskScheduler`/
`ScheduledExecutorService`를 검사하므로 **이쪽도 함께 꺼진다**.
즉 `ScheduledExecutorService` 빈 1개로 두 자동 구성이 동시에 OFF.

---

## "어느 자동 구성이 어떤 프로퍼티를 보는지" 빠른 매핑

```yaml
spring:
  threads:
    virtual:
      enabled: true        # ← 모든 자동 구성이 공유

  task:
    execution:             # @Async / applicationTaskExecutor 영역
      pool:
        max-size: 16       # 가상 스레드 모드에서는 무시됨
      thread-name-prefix: "task-"

    scheduling:            # @Scheduled / taskScheduler 영역
      pool:
        size: 1            # 가상 스레드 모드에서는 무시됨
      thread-name-prefix: "scheduling-"

  main:
    keep-alive: true       # 가상 스레드는 데몬 → @Scheduled로 앱 유지 시 필요
```

### 왜 풀 프로퍼티가 가상 모드에서 무시되는가?

가상 스레드는 풀이 없다. JVM 전역 캐리어 스레드 풀에 스케줄링되며
`SimpleAsyncTaskExecutor`는 매 작업마다 새 가상 스레드를 띄운다.
그래서 `pool.max-size` 같은 프로퍼티는 적용할 대상이 없다.

`spring.task.execution.simple.concurrency-limit`처럼
**가상 스레드용으로 의미 있는 프로퍼티는 별도**로 존재한다.

### 왜 `spring.main.keep-alive=true`가 권장되는가?

가상 스레드는 모두 **데몬 스레드**다. JVM은 모든 스레드가 데몬이면 종료한다.
`@Scheduled` 빈으로만 앱을 살려두는 구조라면, 스케줄러 스레드도 가상=데몬이라
JVM이 즉시 종료될 수 있다. `keep-alive=true`는 부트가 사용자 비-데몬 스레드를
하나 만들어 JVM을 살려둔다.

---

## 정리

1. `spring.threads.virtual.enabled=true`는 **공유 플래그**, 단일 스위치 아님
2. 자동 구성은 영역별로 분리: Async/Scheduler/Tomcat/JMS/Kafka 각자 독립
3. `Executor` 빈 등록 → `applicationTaskExecutor` 영역만 OFF, 다른 영역은 그대로
4. 톰캣 가상 스레드는 `Executor` 빈을 보지 않고 `ProtocolHandler`에 직접 주입
5. 풀 프로퍼티는 가상 모드에서 무시 (풀이 없으니까)
6. `spring.main.keep-alive=true`는 가상 스레드 + `@Scheduled` 조합의 안전장치

## 다음 문서

- `@Scheduled` 자동 구성 자세히 → [04-async-vs-scheduler.md](04-async-vs-scheduler.md)
