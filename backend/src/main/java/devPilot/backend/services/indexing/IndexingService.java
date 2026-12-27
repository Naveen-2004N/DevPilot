package devPilot.backend.services.indexing;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.springframework.stereotype.Service;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;

import devPilot.backend.entity.IndexStatus;
import devPilot.backend.entity.Repository;
import devPilot.backend.exceptions.NotFoundException;
import devPilot.backend.repository.RepositoryRepository;
import devPilot.backend.services.UserService;
import devPilot.backend.services.ai.RagSettings;
import devPilot.backend.services.ai.ResilientEmbeddingModel;
import devPilot.backend.services.github.GitHubRateLimiter;
import devPilot.backend.services.github.GithubApiClient;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.grpc.Collections.Distance;
import io.qdrant.client.grpc.Collections.PayloadSchemaType;
import io.qdrant.client.grpc.Collections.VectorParams;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@RequiredArgsConstructor
@Slf4j
public class IndexingService {
    private static final int VECTOR_BATCH_SIZE = 32;
    private static final int PROGRESS_EVERY_N_FILES = 5;

    private final RepositoryRepository repositoryRepository;
    private final UserService userService;
    private final GithubApiClient gitHubApiClient;
    private final CodeFileFilter fileFilter;
    private final CodeChunker codeChunker;
    private final GitHubRateLimiter rateLimiter;
    private final VectorStore vectorStore;

    @Value("${app.indexing.max-file-bytes:102400}")
    private long maxFileBytes;

    @Value("${spring.ai.vectorstore.qdrant.collection-name:devpilot_code}")
    private String collectionName;

    private final AtomicBoolean repoIdIndexReady = new AtomicBoolean(false);

    public Repository startIndexing(UUID repoId, UUID userId) {
        Repository repo = repositoryRepository.findByIdAndUserId(repoId, userId)
                .orElseThrow(() -> new NotFoundException("Repository not found"));

        repo.setIndexStatus(IndexStatus.INDEXING);
        repo.setFilesProcessed(0);
        repo.setFilesTotal(0);
        repo.setChunkCount(0);
        repo.setErrorMessage(null);
        repo.setUpdatedAt(Instant.now());
        return repositoryRepository.save(repo);
    }

    public void resetAllIndexing(UUID userId) {
        List<Repository> repos = repositoryRepository.findByUserIdOrderByFullNameAsc(userId);
        Instant now = Instant.now();
        for (Repository repo : repos) {
            if (repo.getIndexStatus() != IndexStatus.PENDING || repo.getChunkCount() > 0) {
                deleteExistingVectors(repo.getId().toString());
            }
            repo.setIndexStatus(IndexStatus.PENDING);
            repo.setFilesProcessed(0);
            repo.setFilesTotal(0);
            repo.setChunkCount(0);
            repo.setIndexedAt(null);
            repo.setErrorMessage(null);
            repo.setUpdatedAt(now);
        }
        repositoryRepository.saveAll(repos);
    }

    @Async("indexingExecutor")
     public void indexAsync(UUID repoId, UUID userId) {
        try {
            doIndex(repoId, userId);
        } catch (Exception ex) {
            log.error("Indexing failed for repo {}", repoId, ex);
            markFailed(repoId, ex.getMessage());
        }
    }


    private void doIndex(UUID repoId, UUID userId) {
        Repository repo = repositoryRepository.findById(repoId)
                .orElseThrow(() -> new NotFoundException("Repository not found"));
        String token = userService.decryptAccessToken(userService.requiredById(userId));

        ensureCollectionReady();
        deleteExistingVectors(repoId.toString());

        Map<String, Object> tree = gitHubApiClient.getRepoTree(
                token, repo.getOwner(), repo.getName(), repo.getDefaultBranch());
        List<String> filePaths = listIndexableFiles(tree);

        updateProgress(repoId, filePaths.size(), 0, 0, IndexStatus.INDEXING, null);

        List<Document> batch = new ArrayList<>();
        int processed = 0;
        int totalChunks = 0;

        for (String path : filePaths) {
            try {
                String content = gitHubApiClient.getFileContent(
                        token, repo.getOwner(), repo.getName(), path);
                List<Document> chunks = codeChunker.chunkFile(repoId.toString(), path, content);
                batch.addAll(chunks);
                totalChunks += chunks.size();
                if (batch.size() >= VECTOR_BATCH_SIZE) {
                    vectorStore.add(batch);
                    batch.clear();
                }
            } catch (Exception ex) {
                log.warn("Skipping file {} in {}: {}", path, repo.getFullName(), ex.getMessage());
            }

            processed++;
            if (processed % PROGRESS_EVERY_N_FILES == 0 || processed == filePaths.size()) {
                updateProgress(repoId, filePaths.size(), processed, totalChunks, IndexStatus.INDEXING, null);
            }
            rateLimiter.pause();
        }

        if (!batch.isEmpty()) {
            try {
                vectorStore.add(batch);
            } catch (Exception ex) {
                log.warn("Failed to store final vector batch for {}: {}", repo.getFullName(), ex.getMessage());
            }
        }

        ensureRepoIdPayloadIndex();
        markReady(repoId, filePaths.size(), processed, totalChunks, repo.getFullName());
    }


       @SuppressWarnings("unchecked")
    private List<String> listIndexableFiles(Map<String, Object> tree) {
        if (tree == null || tree.get("tree") == null) {
            return List.of();
        }

        List<Map<String, Object>> entries = (List<Map<String, Object>>) tree.get("tree");
        return entries.stream()
                .filter(entry -> "blob".equals(String.valueOf(entry.get("type"))))
                .filter(entry -> {
                    String path = String.valueOf(entry.get("path"));
                    long size = entry.get("size") instanceof Number n ? n.longValue() : 0L;
                    return fileFilter.isEligible(path, size, maxFileBytes);
                })
                .map(entry -> String.valueOf(entry.get("path")))
                .toList();
    }

    private void deleteExistingVectors(String repoId) {
        ensureRepoIdPayloadIndex();
        try {
            var filter = new FilterExpressionBuilder().eq(RagSettings.METADATA_REPO_ID, repoId).build();
            vectorStore.delete(filter);
        } catch (Exception ex) {
            log.warn("Could not delete existing vectors for repo {}: {}", repoId, ex.getMessage());
        }
    }

    private void ensureCollectionReady() {
        try {
            vectorStore.<QdrantClient>getNativeClient().ifPresent(client -> {
                try {
                    List<String> collections = client.listCollectionsAsync().get(15, TimeUnit.SECONDS);
                    if (!collections.contains(collectionName)) {
                        VectorParams params = VectorParams.newBuilder()
                                .setDistance(Distance.Cosine)
                                .setSize(ResilientEmbeddingModel.DIMENSIONS)
                                .build();
                        client.createCollectionAsync(collectionName, params).get(15, TimeUnit.SECONDS);
                    }
                } catch (Exception ex) {
                    log.warn("Could not verify or create Qdrant collection {}: {}", collectionName, ex.getMessage());
                }
            });
        } catch (Exception ex) {
            log.debug("Qdrant native client unavailable for collection check: {}", ex.getMessage());
        }
    }

    private void ensureRepoIdPayloadIndex() {
        if (repoIdIndexReady.get()) {
            return;
        }
        try {
            vectorStore.<QdrantClient>getNativeClient().ifPresent(client -> {
                try {
                    client.createPayloadIndexAsync(
                            collectionName,
                            RagSettings.METADATA_REPO_ID,
                            PayloadSchemaType.Keyword,
                            null,
                            true,
                            null,
                            null).get(15, TimeUnit.SECONDS);
                    repoIdIndexReady.set(true);
                } catch (Exception ex) {
                    log.debug("Could not ensure Qdrant payload index for {}: {}", RagSettings.METADATA_REPO_ID, ex.getMessage());
                }
            });
        } catch (Exception ex) {
            log.debug("Qdrant native client unavailable for payload index setup: {}", ex.getMessage());
        }
    }

      @Transactional
    protected void updateProgress(
            UUID repoId,
            int total,
            int processed,
            int chunks,
            IndexStatus status,
            String error) {
        repositoryRepository.findById(repoId).ifPresent(repo -> {
            repo.setFilesTotal(total);
            repo.setFilesProcessed(processed);
            repo.setChunkCount(chunks);
            repo.setIndexStatus(status);
            repo.setErrorMessage(error);
            repo.setUpdatedAt(Instant.now());
            repositoryRepository.save(repo);
        });
    }

      @Transactional
    protected void markReady(UUID repoId, int totalFiles, int processedFiles, int totalChunks, String fullName) {
        repositoryRepository.findById(repoId).ifPresent(repo -> {
            repo.setIndexStatus(IndexStatus.READY);
            repo.setFilesTotal(totalFiles);
            repo.setFilesProcessed(processedFiles);
            repo.setChunkCount(totalChunks);
            repo.setIndexedAt(Instant.now());
            repo.setErrorMessage(null);
            repo.setUpdatedAt(Instant.now());
            repositoryRepository.save(repo);
        });
        log.info("Indexed {} files ({} chunks) for {}", processedFiles, totalChunks, fullName);
    }

     @Transactional
    protected void markFailed(UUID repoId, String message) {
        String cleanMessage = message;
        if (message != null && (message.contains("trademark") || message.contains("Repository access blocked"))) {
            cleanMessage = "This repository has been disabled by GitHub Staff due to a Trademark Policy violation. Access is blocked on GitHub's servers.";
        }
        final String finalMsg = cleanMessage;
        repositoryRepository.findById(repoId).ifPresent(repo -> {
            repo.setIndexStatus(IndexStatus.FAILED);
            repo.setErrorMessage(finalMsg != null && finalMsg.length() > 2000
                    ? finalMsg.substring(0, 2000)
                    : finalMsg);
            repo.setUpdatedAt(Instant.now());
            repositoryRepository.save(repo);
        });
    }

}