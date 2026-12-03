package guru.thomasweber.devagent.entity;

import io.quarkus.runtime.annotations.RegisterForReflection;
import org.h2.server.TcpServer;

/**
 * Registers dynamic H2 JDBC server classes required when {@code AUTO_SERVER=TRUE}
 * initializes the embedded database in GraalVM Mandrel native binaries (ADR-001, ADR-012).
 */
@RegisterForReflection(targets = TcpServer.class)
public final class H2NativeReflectionConfig {

    private H2NativeReflectionConfig() {}
}
