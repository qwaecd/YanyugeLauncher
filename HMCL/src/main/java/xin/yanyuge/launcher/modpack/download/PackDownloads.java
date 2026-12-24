// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.download;

import com.google.gson.JsonParseException;
import org.glavo.url.WebURL;
import org.jackhuang.hmcl.download.DownloadCandidate;
import org.jackhuang.hmcl.download.DownloadCandidates;
import org.jackhuang.hmcl.download.DownloadProvider;
import org.jackhuang.hmcl.download.InstallStage;
import org.jackhuang.hmcl.task.FetchTask;
import org.jackhuang.hmcl.task.FileDownloadTask;
import org.jackhuang.hmcl.task.Task;
import org.jackhuang.hmcl.task.TaskStage;
import org.jackhuang.hmcl.util.CacheRepository;
import org.jackhuang.hmcl.util.DigestUtils;
import org.jackhuang.hmcl.util.io.ChecksumMismatchException;
import org.jackhuang.hmcl.util.io.UrlResponseInfo;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import xin.yanyuge.launcher.modpack.manifest.PackManifest.*;
import xin.yanyuge.launcher.modpack.subscription.PackTrust;
import xin.yanyuge.launcher.modpack.subscription.PackTrust.Publication;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executor;

/// Per-publication download adapter. Each task returns a new verified staging file owned by the caller.
@NotNullByDefault
public final class PackDownloads {
    /// Content key used by the signed protocol and HMCL cache.
    private static final String HASH = "SHA-256";

    /// Verified source of all entries and the relative URL base.
    private final Publication publication;

    /// User-selected mirror and retry rules.
    private final DownloadProvider provider;

    /// The dependency manager's shared cache.
    private final CacheRepository cache;

    /// Lazy exact-version metadata lookup.
    private final PlatformFiles platforms;

    /// Verifies once for the entire batch, including callers that constructed a Publication manually.
    public PackDownloads(DownloadProvider provider, CacheRepository cache, PackTrust trust, Publication publication) throws IOException {
        this(provider, cache, trust.reverify(publication), PlatformFiles::lookup);
    }

    /// Allows isolated cache and platform fixtures in tests.
    PackDownloads(DownloadProvider provider, CacheRepository cache, Publication publication, PlatformFiles platforms) {
        this.provider = provider;
        this.cache = cache;
        this.publication = publication;
        this.platforms = platforms;
    }

    /// Creates a single-use task. Supply an existing private staging directory and an optional read-only local file.
    /// No manifest path is ever resolved against the active instance by this adapter.
    public Task<Path> stage(Entry entry, Path staging, @Nullable Path local) {
        if (!publication.manifest().files().contains(entry))
            throw new IllegalArgumentException("File not in verified publication");
        return new StageTask(entry, staging, local);
    }

    /// The staging worker also owns synchronous downloads that are invisible to the outer executor.
    public static boolean isTransfer(Task<?> task) {
        return task instanceof StageTask;
    }

    /// Only the explicit loopback development origin may use cleartext transport.
    private boolean allowed(URI uri) {
        URI base = publication.directory();
        return uri.getHost() != null && uri.getRawUserInfo() == null && uri.getRawFragment() == null
                && uri.getPort() != 0 && uri.getPort() <= 65535
                && ("https".equalsIgnoreCase(uri.getScheme()) || ("http".equals(base.getScheme())
                && "http".equals(uri.getScheme()) && "127.0.0.1".equals(uri.getHost()) && uri.getPort() == base.getPort()));
    }

    /// Sort platforms stably without changing declaration order within a platform.
    private static int priority(Source source) {
        return source instanceof Modrinth ? 0 : source instanceof CurseForge ? 1 : 2;
    }

    /// One entry, with a fresh deduplication set and cancellation boundary per execution.
    @NotNullByDefault
    private final class StageTask extends Task<Path> {
        /// Target content, never a destination path.
        private final Entry entry;

        /// Caller-owned staging area.
        private final Path staging;

        /// Original file, if supplied.
        private final @Nullable Path local;

        /// URLs already attempted after applying HMCL mirror rules.
        private final Set<String> attempted = new HashSet<>();

        /// Captures inputs without accessing the filesystem.
        StageTask(Entry entry, Path staging, @Nullable Path local) {
            this.entry = entry;
            this.staging = staging;
            this.local = local;
            setName(entry.path());
        }

        /// Keep synchronous platform operations off the UI thread.
        @Override
        protected Executor getExecutor() {
            return FetchTask.getDownloadExecutor();
        }

        /// Groups downloads under the existing modpack progress stage.
        @Override
        public TaskStage getStage() {
            return InstallStage.MODPACK_DOWNLOAD;
        }

        /// Only publish a verified result. Clean up the staging file even on cancellation.
        @Override
        public void execute() throws Exception {
            checkCancellation();
            if (!Files.isDirectory(staging, LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Invalid pack staging directory");
            Path output = Files.createTempFile(staging, "pack-", ".part");
            boolean complete = false;
            try {
                if (!reuse(local, output) && !reuse(cache.checkExistentFile(null, HASH, entry.sha256()).orElse(null), output))
                    download(output);
                checkCancellation();
                updateProgress(1.0);
                setResult(output);
                complete = true;
            } finally {
                if (!complete)
                    Files.deleteIfExists(output);
            }
        }

        /// Never pass the live file as a cache candidate: HMCL may replace it with a hard link.
        private boolean reuse(@Nullable Path input, Path output) throws IOException {
            if (input == null || !Files.isRegularFile(input, LinkOption.NOFOLLOW_LINKS) || Files.size(input) != entry.size())
                return false;
            Files.copy(input, output, StandardCopyOption.REPLACE_EXISTING);
            return Files.size(output) == entry.size() && entry.sha256().equals(DigestUtils.digestToString(HASH, output));
        }

        /// Checks before each platform operation and during every decoded body.
        private void checkCancellation() {
            if (isCancelled())
                throw new CancellationException();
        }

        /// Direct links precede API lookup. No network failure can synthesize an extra HTTP origin.
        private void download(Path output) throws Exception {
            IOException exhausted = new IOException("No verified download for " + entry.path());
            for (Source source : entry.sources().stream().sorted(Comparator.comparingInt(PackDownloads::priority)).toList()) {
                checkCancellation();
                @Nullable URI direct = source instanceof Http http ? publication.directory().resolve(http.url())
                        : source instanceof Modrinth mod ? mod.url() : ((CurseForge) source).url();
                if (direct != null && attempt(direct.toString(), output, exhausted))
                    return;
                if (source instanceof Http)
                    continue;
                checkCancellation();
                try {
                    for (String url : platforms.resolve(provider, source, entry)) {
                        if (attempt(url, output, exhausted))
                            return;
                    }
                } catch (IOException | IllegalArgumentException | JsonParseException e) {
                    exhausted.addSuppressed(new IOException("Platform lookup failed for " + source.getClass().getSimpleName()));
                }
            }
            throw exhausted;
        }

        /// Reuse provider order and per-candidate timeouts. Do not expose query strings in caller diagnostics.
        private boolean attempt(String url, Path output, IOException exhausted) throws Exception {
            checkCancellation();
            try {
                if (!allowed(URI.create(url)))
                    return false;
                List<DownloadCandidate> candidates = new ArrayList<>();
                for (DownloadCandidate candidate : provider.getDownloadCandidates(url).getCandidates()) {
                    if (candidate.url() != null && allowed(URI.create(candidate.displayUrl()))
                            && attempted.add(candidate.displayUrl()))
                        candidates.add(candidate);
                }
                if (candidates.isEmpty())
                    return false;
                new Transfer(DownloadCandidates.of(candidates), output).run();
                return true;
            } catch (IOException | IllegalArgumentException e) {
                // FetchTask wraps the last candidate's failure with its URL. Keep only the category.
                if (e instanceof ChecksumMismatchException || e.getCause() instanceof ChecksumMismatchException)
                    exhausted.addSuppressed(new IOException("Pack checksum mismatch"));
                else
                    exhausted.addSuppressed(new IOException("Download failed: " + e.getClass().getSimpleName()));
                return false;
            }
        }

        /// Uses HMCL retries, temporary files, streaming SHA-256 validation and cache writes.
        @NotNullByDefault
        private final class Transfer extends FileDownloadTask {
            /// Adds an exact length check to both cached and downloaded results.
            Transfer(DownloadCandidates candidates, Path target) {
                super(candidates, target, new IntegrityCheck(HASH, entry.sha256()));
                setCacheRepository(cache);
                setCaching(true);
                addIntegrityCheckHandler((file, destination) -> {
                    if (Files.size(file) != entry.size())
                        throw new IOException("Unexpected pack file size");
                });
            }

            /// Cache hits were already checked and copied by the parent before platform resolution.
            @Override
            protected @Nullable Path findCachedFile() {
                return null;
            }

            /// A nested synchronous fetch has no executor cancellation supplier of its own.
            @Override
            protected void beforeDownload(WebURL url) {
                checkCancellation();
            }

            /// Reject downgrade redirects before the next request.
            @Override
            protected void checkRedirect(WebURL target) throws IOException {
                checkCancellation();
                if (!allowed(URI.create(target.href())))
                    throw new IOException("Untrusted pack redirect");
            }

            /// Bound decoded bytes even for compressed and chunked responses.
            @Override
            protected Context<@Nullable Void> getContext(@Nullable UrlResponseInfo response, boolean checkETag,
                                                          @Nullable String bmclapiHash) throws IOException {
                Context<@Nullable Void> sink = super.getContext(response, checkETag, bmclapiHash);
                return new Context<>() {
                    /// Number of decoded bytes accepted across resumed requests.
                    private long count;

                    /// Forward only bytes inside the signed length and relay progress to the outer task.
                    @Override
                    public void write(byte[] bytes, int offset, int length) throws IOException {
                        checkCancellation();
                        if (length > entry.size() - count)
                            throw new IOException("Pack file exceeds signed size");
                        sink.write(bytes, offset, length);
                        count += length;
                        StageTask.this.updateProgress(count, entry.size());
                    }

                    /// HMCL checks the file before replacing the staging target.
                    @Override
                    public @Nullable Void finish() throws IOException {
                        return sink.finish();
                    }

                    /// Discard incomplete response data.
                    @Override
                    public void close() throws IOException {
                        sink.close();
                    }
                };
            }
        }
    }
}
