package ca.bazlur.modern.concurrency.c04;

import module java.base;

import static ca.bazlur.modern.concurrency.c04.Utils.log;
import static java.util.concurrent.StructuredTaskScope.open;

public class RateLimitedAPIService {
    private final Semaphore semaphore = new Semaphore(3);

    public List<String> fetchDataWithRateLimit() throws InterruptedException {
        var endpoints = List.of(
                "api/users", "api/orders", "api/products",
                "api/analytics", "api/reports", "api/logs"
        );

        // Allow maximum 3 concurrent API calls
        var rateLimitedJoiner = new RateLimitedJoiner<String>(3);

        try (var scope = open(rateLimitedJoiner)) {
            for (String endpoint : endpoints) {
                scope.fork(() -> callAPI(endpoint));                    // ① 서브 태스크를 생성하고 실행
            }

            var results = scope.join();                                 // ② 모든 서브 태스크가 완료될 때까지 기다림

            log("Completed " + results.size() +
                    " API calls with rate limiting");
            return results;
        }
    }

    private String callAPI(String endpoint) throws InterruptedException {
        if (endpoint.equals("api/analytics")) {
            throw new RuntimeException("Simulated failure for analytics API");
        }
        log("Starting API call: " + endpoint);
        Thread.sleep(Duration.ofMillis(500 + new Random().nextInt(1000)));
        log("Completed API call: " + endpoint);
        return "Response from " + endpoint;
    }

    private String rateLimitedCall(String endpoint) throws InterruptedException {
        semaphore.acquire();
        try {
            return callAPI(endpoint);
        } finally {
            semaphore.release();  // 성공/실패 무관하게 항상 해제
        }
    }

    void main() {
        var service = new RateLimitedAPIService();
        try {
            var results = service.fetchDataWithRateLimit();
            log("All results: " + results);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log("Service interrupted");
        }
    }
}
