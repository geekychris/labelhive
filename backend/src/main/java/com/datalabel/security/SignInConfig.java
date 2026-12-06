package com.datalabel.security;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Settings and role mapping shared by every profile. */
@Configuration
@EnableConfigurationProperties({OidcProperties.class, LocalLoginProperties.class})
public class SignInConfig {

    @Bean
    public RoleMapper roleMapper(OidcProperties props) { return new RoleMapper(props); }
}
