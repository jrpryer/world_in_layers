package io.github.jrpryer.worldinlayers;

import org.springframework.boot.builder.SpringApplicationBuilder;

/**
 * Starts the app in ADMIN MODE: the public map plus the QA tools at http://127.0.0.1:8090/admin/.
 * There is no login: admin mode only listens on this computer (see application-admin.properties).
 * The public deployment uses {@link WorldInLayersApplication}, which never enables these tools.
 */
public class AdminApplication {

	public static void main(String[] args) {
		new SpringApplicationBuilder(WorldInLayersApplication.class).profiles("admin").run(args);
	}
}
