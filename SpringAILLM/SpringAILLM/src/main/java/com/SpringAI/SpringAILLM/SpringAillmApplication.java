package com.SpringAI.SpringAILLM;

import com.SpringAI.SpringAILLM.config.KaryaVoiceProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(KaryaVoiceProperties.class)
public class SpringAillmApplication {

	public static void main(String[] args) {
		SpringApplication.run(SpringAillmApplication.class, args);
	}
}
