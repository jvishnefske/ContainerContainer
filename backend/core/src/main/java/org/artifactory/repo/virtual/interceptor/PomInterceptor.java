/*
 *
 * Artifactory is a binaries repository manager.
 * Copyright (C) 2018 JFrog Ltd.
 *
 * Artifactory is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 * Artifactory is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with Artifactory.  If not, see <http://www.gnu.org/licenses/>.
 *
 */

package org.artifactory.repo.virtual.interceptor;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import jakarta.annotation.Nonnull;
import jakarta.inject.Inject;
import org.apache.commons.io.IOUtils;
import org.apache.http.HttpStatus;
import org.artifactory.api.repo.exception.RepoRejectException;
import org.artifactory.api.repo.exception.maven.BadPomException;
import org.artifactory.descriptor.repo.PomCleanupPolicy;
import org.artifactory.descriptor.repo.RepoType;
import org.artifactory.factory.InfoFactoryHolder;
import org.artifactory.fs.MutableFileInfo;
import org.artifactory.fs.RepoResource;
import org.artifactory.mime.MavenNaming;
import org.artifactory.model.VirtualRepoConfig;
import org.artifactory.repo.InternalRepoPathFactory;
import org.artifactory.repo.Repo;
import org.artifactory.repo.RepoPath;
import org.artifactory.repo.SaveResourceContext;
import org.artifactory.repo.service.InternalRepositoryService;
import org.artifactory.repo.virtual.VirtualRepo;
import org.artifactory.repo.virtual.interceptor.transformer.PomTransformer;
import org.artifactory.request.InternalRequestContext;
import org.artifactory.request.RemoteRequestException;
import org.artifactory.resource.FileResource;
import org.artifactory.resource.RepoResourceInfo;
import org.artifactory.resource.ResourceStreamHandle;
import org.artifactory.resource.UnfoundRepoResource;
import org.artifactory.storage.StorageException;
import org.artifactory.util.ExceptionUtils;
import org.artifactory.util.PackageTypeConfigFields;
import org.jfrog.storage.binstore.exceptions.BinaryRejectedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Intercepts pom resources, transforms the pom according to the policy and saves it to the local storage.
 *
 * @author Eli Givoni
 */
@Component
public class PomInterceptor extends VirtualRepoInterceptorBase {
    private static final Logger log = LoggerFactory.getLogger(PomInterceptor.class);

    private InternalRepositoryService repoService;
    private final Cache<String, String> notModifiedPomsCache;

    @Inject
    public PomInterceptor(InternalRepositoryService repoService) {
        this.repoService = repoService;
        notModifiedPomsCache = CacheBuilder.newBuilder()
                .maximumSize(100_000)
                .expireAfterAccess(12, TimeUnit.HOURS)
                .build();
    }

    PomCleanupPolicy getPomRepositoryReferencesCleanupPolicy(VirtualRepoConfig repoConfig) {
        String pomCleanupPolicy =
                repoConfig.getPackageTypeConfig()
                        .get(PackageTypeConfigFields.POM_REPOSITORY_REFERENCES_CLEANUP_POLICY.getKey());
        if (pomCleanupPolicy != null) {
            return PomCleanupPolicy.valueOf(pomCleanupPolicy);
        } else {
            log.debug("Could not find pom cleanup policy configuration, using the default `discard_active_reference`");
            // default behaviour
            return PomCleanupPolicy.discard_active_reference;
        }
    }

    @Override
    @Nonnull
    public RepoResource onBeforeReturn(VirtualRepo virtualRepo, InternalRequestContext context, RepoResource resource) {
        // intercept only poms for maven-group or generic repositories
        VirtualRepoConfig virtualRepoConfig = virtualRepo.getRepoConfig();
        RepoType packageType = virtualRepoConfig.getPackageType();
        if (!isRelevantRepoType(packageType) || !MavenNaming.isPom(context.getResourcePath())) {
            return resource;
        }

        PomCleanupPolicy cleanupPolicy = getPomRepositoryReferencesCleanupPolicy(virtualRepoConfig);
        if (cleanupPolicy.equals(PomCleanupPolicy.nothing)) {
            return resource;
        }

        RepoPath responseRepoPath = resource.getResponseRepoPath();
        if (responseRepoPath == null) {
            // no repository served the resource (a blocked resource, for one), so there is no pom content to clean
            return resource;
        }

        if (isPomNotModifiedCached(resource)) {
            if (log.isTraceEnabled()) {
                log.trace("Cache hit of unmodified pom '{}'", resource.getRepoPath().toPath());
            }
            return resource;
        }

        String transformedPom;
        PomTransformer transformer;
        String transformErrorMsgPrefix = "Failed to transform pom file";
        try {
            String pomAsString = getResourceContentAndBumpStats(context, resource, responseRepoPath.getRepoKey());
            transformer = new PomTransformer(pomAsString, cleanupPolicy);
            transformedPom = transformer.transform();
        } catch (RepoRejectException | BinaryRejectedException rre) {
            log.debug(transformErrorMsgPrefix, rre);
            return new UnfoundRepoResource(resource.getRepoPath(), transformErrorMsgPrefix + ": " + rre.getMessage(),
                    rre.getErrorCode());
        } catch (IOException e) {
            if (ExceptionUtils.getRootCause(e) instanceof BadPomException) {
                log.warn("{} : {}", transformErrorMsgPrefix, e.getMessage());
            } else if (e instanceof RemoteRequestException er && er.getRemoteReturnCode() == HttpStatus.SC_NOT_FOUND) {
                log.debug(transformErrorMsgPrefix, er);
            } else {
                log.debug(transformErrorMsgPrefix, e);
                log.error(e.getMessage());
            }
            return new UnfoundRepoResource(resource.getRepoPath(), transformErrorMsgPrefix + ": " + e.getMessage());
        } catch (StorageException e) {
            log.debug(transformErrorMsgPrefix, e);
            log.error("{} : {}", transformErrorMsgPrefix, e.getMessage());
            return new UnfoundRepoResource(resource.getRepoPath(), transformErrorMsgPrefix + ": " + e.getMessage());
        }

        if (!transformer.isPomChanged()) {
            cacheNotModifiedPom(resource);
            return resource;
        }

        String resourcePath = resource.getResponseRepoPath().getPath();
        RepoPath virtualCachePath = InternalRepoPathFactory.create(virtualRepo.getKey(), resourcePath);
        MutableFileInfo fileInfo = InfoFactoryHolder.get().createFileInfo(virtualCachePath);
        long now = System.currentTimeMillis();
        fileInfo.setCreated(now);
        fileInfo.setLastModified(now);
        fileInfo.createTrustedChecksums();
        fileInfo.setSize(transformedPom.length());
        RepoResource transformedResource = new FileResource(fileInfo);

        try {
            SaveResourceContext saveResourceContext = new SaveResourceContext.Builder(transformedResource,
                    IOUtils.toInputStream(transformedPom, "utf-8")).build();
            transformedResource = repoService.saveResource(virtualRepo, saveResourceContext);
        } catch (IOException e) {
            String message = "Failed to import file to local storage";
            log.error(message, e);
            return new UnfoundRepoResource(resource.getRepoPath(), message + ": " + e.getMessage());
        } catch (RepoRejectException | BinaryRejectedException rre) {
            String message = "Failed to import file to local storage";
            log.debug(message, rre);
            return new UnfoundRepoResource(resource.getRepoPath(), message + ": " + rre.getMessage(),
                    rre.getErrorCode());
        }
        return transformedResource;
    }

    private boolean isRelevantRepoType(RepoType packageType) {
        return packageType.isMavenGroup() || RepoType.Generic.equals(packageType);
    }

    private boolean isPomNotModifiedCached(RepoResource resource) {
        return getResourceCacheKey(resource).filter(s -> notModifiedPomsCache.getIfPresent(s) != null).isPresent();
    }

    private void cacheNotModifiedPom(RepoResource resource) {
        getResourceCacheKey(resource).ifPresent(s -> notModifiedPomsCache.put(s, ""));
    }

    private Optional<String> getResourceCacheKey(RepoResource resource) {
        return Optional.ofNullable(resource.getInfo()).map(RepoResourceInfo::getSha1);
    }

    private String getResourceContentAndBumpStats(InternalRequestContext context, RepoResource resource,
            String repoKey) throws IOException, RepoRejectException {
        Repo repository = repoService.repositoryByKey(repoKey);
        ResourceStreamHandle handle = repoService.getResourceStreamHandle(context, repository, resource);
        InputStream inputStream = handle.getInputStream();
        return streamToStringOrEmpty(inputStream);
    }

    private String streamToStringOrEmpty(InputStream inputStream) throws IOException {
        String pomAsString = "";
        if (inputStream != null) {
            try {
                pomAsString = IOUtils.toString(inputStream, StandardCharsets.UTF_8);
            } finally {
                IOUtils.closeQuietly(inputStream);
            }
        }
        return pomAsString;
    }
}