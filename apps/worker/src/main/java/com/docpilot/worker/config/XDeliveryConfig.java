package com.docpilot.worker.config;

import com.docpilot.worker.delivery.social.XDeliveryProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(XDeliveryProperties.class)
public class XDeliveryConfig {
}
