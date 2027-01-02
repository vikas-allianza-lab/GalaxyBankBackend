package com.abcbank.mobile_banking;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(
		scanBasePackages = { "com.abcbank.mobile_banking", "com.abcbank.portal", "com.abcbank.cbshub", "com.abcbank.internetbanking" },
		nameGenerator = org.springframework.context.annotation.FullyQualifiedAnnotationBeanNameGenerator.class)
public class MobileBankingApplication {

	public static void main(String[] args) {
		SpringApplication.run(MobileBankingApplication.class, args);
	}

}
