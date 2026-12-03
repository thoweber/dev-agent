package guru.thomasweber.devagent.remote;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RemoteExceptionTest {

    @Test
    @DisplayName("Given RemoteException constructors - when created - then retain message and cause")
    void givenConstructors_whenCreated_thenRetainMessageAndCause() {
        IllegalStateException cause = new IllegalStateException("root");
        RemoteException ex1 = new RemoteException("msg");
        RemoteException ex2 = new RemoteException("wrapped", cause);

        assertThat(ex1.getMessage()).isEqualTo("msg");
        assertThat(ex2.getMessage()).isEqualTo("wrapped");
        assertThat(ex2.getCause()).isSameAs(cause);
    }
}
