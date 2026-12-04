package org.oss_tsukuba;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

@Configuration
public class RestTemplateConfig {

    @Value("${jwt-server.idp-connect-timeout:10}")
    private int connectTimeout;

    @Value("${jwt-server.idp-read-timeout:30}")
    private int readTimeout;

    /*
     * RestTemplate to access the token endpoint of the identity provider.
     *
     * The timeouts are not set by default.  Without them, the request
     * threads are occupied forever when the identity provider does not
     * respond, and the JWT server stops responding.
     */
    @Bean
    public RestTemplate idpRestTemplate() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeout * 1000);
        factory.setReadTimeout(readTimeout * 1000);

        return new RestTemplate(factory);
    }
}
