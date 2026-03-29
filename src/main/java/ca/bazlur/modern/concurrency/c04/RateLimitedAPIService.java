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

        var joiner = new RateLimitedJoiner<String>();

        try (var scope = open(joiner)) {
            for (String endpoint : endpoints) {
                scope.fork(() -> rateLimitedCall(endpoint));
            }

            return scope.join();
        }
    }

    private String rateLimitedCall(String endpoint) throws InterruptedException {
        semaphore.acquire();
        try {
            return callAPI(endpoint);
        } finally {
            semaphore.release();
        }
    }

    private String callAPI(String endpoint) throws InterruptedException {
        log("Starting API call: " + endpoint);
        Thread.sleep(Duration.ofMillis(500 + new Random().nextInt(1000)));
        log("Completed API call: " + endpoint);
        return "Response from " + endpoint;
    }

    void main() {
        var service = new RateLimitedAPIService();
        try {
            var results = service.fetchDataWithRateLimit();
            log("All results: " + results);
        } catch (StructuredTaskScope.FailedException e) {
            log("Task failed: " + e.getCause().getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log("Service interrupted");
        }
    }
}
