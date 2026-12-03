package guru.thomasweber.devagent.remote;

import io.quarkus.runtime.annotations.RegisterForReflection;

/**
 * Strongly-typed domain exception for remote GitHub and SonarCloud client failures.
 */
@RegisterForReflection
public class RemoteException extends RuntimeException {

    public RemoteException(String message) {
        super(message);
    }

    public RemoteException(String message, Throwable cause) {
        super(message, cause);
    }
}
