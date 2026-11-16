package com.sfaas3.team3.fms.mqtt;

import io.moquette.broker.Server;
import io.moquette.broker.config.IConfig;
import io.moquette.broker.config.MemoryConfig;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.function.BooleanSupplier;

/**
 * 통합 테스트용 브로커 선택.
 * <ul>
 *   <li>환경변수 FMS_MQTT_URL(예: tcp://localhost:1883)이 있으면 그 브로커(예: Mosquitto)를 쓴다.
 *   <li>없으면 임베디드 Moquette 를 띄운다 — <b>Mosquitto 가 아니다</b>.
 * </ul>
 */
public final class BrokerSupport {
    private Server embedded;
    private final String url;
    private final boolean external;

    private BrokerSupport(String url, boolean external, Server embedded) {
        this.url = url;
        this.external = external;
        this.embedded = embedded;
    }

    public static BrokerSupport start() throws IOException {
        String env = System.getenv("FMS_MQTT_URL");
        if (env != null && !env.isBlank()) {
            return new BrokerSupport(env.trim(), true, null);
        }
        return startEmbedded();
    }

    /** 환경변수와 상관없이 항상 새 임베디드 Moquette(공유 브로커에 흔적을 남기면 안 되는 시험용). */
    public static BrokerSupport startEmbedded() throws IOException {
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        Path data = Files.createTempDirectory("fms-moquette");
        Properties p = new Properties();
        p.setProperty(IConfig.HOST_PROPERTY_NAME, "127.0.0.1");
        p.setProperty(IConfig.PORT_PROPERTY_NAME, String.valueOf(port));
        p.setProperty(IConfig.ALLOW_ANONYMOUS_PROPERTY_NAME, "true");
        p.setProperty(IConfig.DATA_PATH_PROPERTY_NAME, data.toString());
        p.setProperty(IConfig.PERSISTENCE_ENABLED_PROPERTY_NAME, "false");
        Server server = new Server();
        server.startServer(new MemoryConfig(p));
        return new BrokerSupport("tcp://127.0.0.1:" + port, false, server);
    }

    public String url() {
        return url;
    }

    /** 사람이 읽는 브로커 종류 (보고용). */
    public String kind() {
        return external ? "external broker " + url : "embedded Moquette (Mosquitto 아님)";
    }

    public void stop() {
        if (embedded != null) {
            embedded.stopServer();
            embedded = null;
        }
    }

    /** 조건이 참이 될 때까지 최대 timeoutMs 폴링. */
    public static boolean await(BooleanSupplier cond, long timeoutMs) {
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            try {
                if (cond.getAsBoolean()) {
                    return true;
                }
            } catch (RuntimeException ignored) {
                // 아직 준비되지 않은 상태(예: 항목 없음)
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return cond.getAsBoolean();
    }
}
