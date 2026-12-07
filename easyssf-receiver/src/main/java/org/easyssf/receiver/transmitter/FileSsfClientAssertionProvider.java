package org.easyssf.receiver.transmitter;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.easyssf.core.support.SsfAssert;

/**
 * {@link SsfClientAssertionProvider} that reads the assertion from a file, such as the
 * projected service account token of a Kubernetes pod
 * ({@code /var/run/secrets/tokens/<name>}). The file is read for every token request, as
 * the platform replaces the token before it expires.
 */
public class FileSsfClientAssertionProvider implements SsfClientAssertionProvider {

    private final Path file;

    /**
     * @param file the file that holds the JWT and nothing else; it need not exist yet
     */
    public FileSsfClientAssertionProvider(Path file) {
        SsfAssert.notNull(file, "file must not be null");
        this.file = file;
    }

    @Override
    public String getClientAssertion() {
        String assertion;
        try {
            assertion = Files.readString(this.file, StandardCharsets.UTF_8).strip();
        }
        catch (IOException ex) {
            throw new UncheckedIOException("Could not read the client assertion from " + this.file, ex);
        }
        if (assertion.isEmpty()) {
            throw new IllegalStateException("The client assertion file " + this.file + " is empty");
        }
        return assertion;
    }

    @Override
    public String toString() {
        return "client assertion file " + this.file;
    }

}
