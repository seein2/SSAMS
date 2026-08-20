package com.ssams;

import org.springframework.boot.SpringApplication;

public class TestSsamsApplication {

	public static void main(String[] args) {
		SpringApplication.from(SsamsApplication::main).with(TestcontainersConfiguration.class).run(args);
	}

}
