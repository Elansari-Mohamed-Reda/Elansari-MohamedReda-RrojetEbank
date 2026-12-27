package com.lumenbank.discovery;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
        "eureka.client.register-with-eureka=false",
        "eureka.client.fetch-registry=false",
        "server.port=0"
})
class DiscoveryServiceApplicationTests {

    @Test
    void contextLoads() {
    }
}
