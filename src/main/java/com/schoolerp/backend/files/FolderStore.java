package com.schoolerp.backend.files;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** A folder on this computer, for developing and tests. */
class FolderStore implements FileStore {
    private final Path folder;

    FolderStore(Path folder) { this.folder = folder.toAbsolutePath().normalize(); }

    @Override
    public void put(String place, Path content, String type) throws IOException {
        Path to = at(place);
        Files.createDirectories(to.getParent());
        Files.copy(content, to, StandardCopyOption.REPLACE_EXISTING);
    }

    @Override
    public InputStream get(String place) throws IOException { return Files.newInputStream(at(place)); }

    @Override
    public void delete(String place) throws IOException { Files.deleteIfExists(at(place)); }

    private Path at(String place) throws IOException {
        Path p = folder.resolve(place).normalize();
        if (!p.startsWith(folder)) throw new IOException("Outside the folder");
        return p;
    }
}
