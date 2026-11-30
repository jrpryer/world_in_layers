package io.github.jrpryer.worldinlayers.admin;

import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Admin mode has no login, so it refuses to start unless it only listens on this computer. Set
 * {@code admin.allow-remote=true} only when the instance is reachable solely through your own private
 * network or VPN.
 */
@Component
@Profile("admin")
class AdminSafetyCheck {

	static final Set<String> LOOPBACK = Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1", "localhost");

	AdminSafetyCheck(@Value("${server.address:}") String address, @Value("${admin.allow-remote:false}") boolean allowRemote) {
		check(address, allowRemote);
	}

	static void check(String address, boolean allowRemote) {
		if (!allowRemote && !LOOPBACK.contains(address == null ? "" : address.strip())) {
			throw new IllegalStateException("Admin mode has no login, so it must only listen on this computer: set "
					+ "server.address=127.0.0.1 (currently '" + address + "'). Set admin.allow-remote=true only behind "
					+ "your own private network or VPN.");
		}
	}
}
