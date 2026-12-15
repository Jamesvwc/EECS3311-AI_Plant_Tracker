package com.plantorganizer;

import java.util.Arrays;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import com.plantorganizer.eval.EvalSession;

@SpringBootApplication
public class PlantOrganizerApplication {

	public static void main(String[] args) {
		if (Arrays.asList(args).contains(EvalSession.FLAG)) {
			// Stage 3: KUMA evaluation mode. No web server; JSON lines on stdin/stdout.
			EvalSession.launch();
			return;
		}
		SpringApplication.run(PlantOrganizerApplication.class, args);
	}

}
