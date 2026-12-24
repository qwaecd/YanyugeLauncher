// SPDX-FileCopyrightText: Copyright (C) 2020 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.upgrade;

import org.glavo.url.WebURL;
import org.jackhuang.hmcl.task.FileDownloadTask;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

final class HMCLDownloadTask extends FileDownloadTask {

    private final RemoteVersion.Type archiveFormat;

    public HMCLDownloadTask(RemoteVersion version, Path target) {
        super(version.url(), target, version.integrityCheck());
        archiveFormat = version.type();
    }

    /// Release objects must be served directly by the configured host.
    @Override
    protected void checkRedirect(WebURL target) throws IOException {
        throw new IOException("Launcher download redirects are not allowed");
    }

    @Override
    public void execute() throws Exception {
        super.execute();

        try {
            Path target = getPath();
            switch (archiveFormat) {
                case JAR:
                    break;
                default:
                    throw new IllegalArgumentException("Unknown format: " + archiveFormat);
            }
        } catch (Throwable e) {
            try {
                Files.deleteIfExists(getPath());
            } catch (Throwable e2) {
                e.addSuppressed(e2);
            }
            throw e;
        }
    }

}
