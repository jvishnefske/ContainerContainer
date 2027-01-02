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

package org.artifactory.model.fs;

import com.google.common.annotations.VisibleForTesting;
import jakarta.annotation.Nonnull;
import jakarta.xml.bind.annotation.XmlAccessType;
import jakarta.xml.bind.annotation.XmlAccessorType;
import jakarta.xml.bind.annotation.XmlTransient;
import jakarta.xml.bind.annotation.XmlType;
import jakarta.xml.bind.annotation.adapters.XmlAdapter;
import jakarta.xml.bind.annotation.adapters.XmlJavaTypeAdapter;
import org.artifactory.fs.ItemInfo;
import org.artifactory.fs.MutableItemInfo;
import org.artifactory.model.common.RepoPathImpl;
import org.artifactory.repo.RepoPath;
import org.artifactory.storage.db.DbService;
import org.artifactory.util.RepoPathUtils;

import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * @author yoavl
 */
@XmlAccessorType(XmlAccessType.FIELD)
public abstract class ItemInfoImpl implements InternalItemInfo {

    @XmlJavaTypeAdapter(RepoPathAdapter.class)
    private RepoPath repoPath;
    private String name;
    private long created;
    protected long lastModified;
    @VisibleForTesting
    transient LongSupplier currentTimeSupplier = System::currentTimeMillis;

    /**
     * Unique database identifier. {@link org.artifactory.storage.db.DbService#NO_DB_ID} if not persisted yet.
     */
    @XmlTransient
    protected long id = DbService.NO_DB_ID;

    public ItemInfoImpl() {
        // for JAXB
    }

    ItemInfoImpl(RepoPath repoPath) {
        initRepoPath(repoPath);
        this.created = currentTimeSupplier.getAsLong();
        this.lastModified = this.created;
    }

    ItemInfoImpl(RepoPath repoPath, long id) {
        this(repoPath);
        this.id = id;
    }

    ItemInfoImpl(org.artifactory.fs.ItemInfo info) {
        initRepoPath(info.getRepoPath());
        this.id = info.getId();
        this.created = ItemInfoUtils.isUpdateCreatedTimestampOnCopyOrMoveEnabled()
                ? currentTimeSupplier.getAsLong() : info.getCreated();
        setLastModified(info.getLastModified());
    }

    private void initRepoPath(RepoPath repoPath) {
        Objects.requireNonNull(repoPath, "RepoPath cannot be null");
        if (isFolder()) {
            this.repoPath = RepoPathUtils.toFolderRepoPath(repoPath);
        } else {
            this.repoPath = RepoPathUtils.toFileRepoPath(repoPath);
        }
        this.name = repoPath.getName();
    }

    @Override
    public long getId() {
        return id;
    }

    @Override
    public RepoPath getRepoPath() {
        return repoPath;
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public String getRepoKey() {
        return repoPath.getRepoKey();
    }

    /**
     * @return The path part of the repo path of this item (ie, path without the repository key).
     */
    @Override
    public String getRelPath() {
        return repoPath.getPath();
    }

    @Override
    public long getCreated() {
        return created;
    }

    @Override
    public void setCreated(long created) {
        this.created = created;
    }

    @Override
    public long getLastModified() {
        return lastModified;
    }

    @Override
    public final void setLastModified(long lastModified) {
        if (lastModified > 0L) {
            this.lastModified = lastModified;
        } else {
            this.lastModified = this.created;
        }
    }

    @Override
    public String getModifiedBy() {
        return getAdditionalInfo().getModifiedBy();
    }

    @Override
    public void setModifiedBy(String name) {
        getAdditionalInfo().setModifiedBy(name);
    }

    @Override
    public String getCreatedBy() {
        return getAdditionalInfo().getCreatedBy();
    }

    @Override
    public void setCreatedBy(String name) {
        getAdditionalInfo().setCreatedBy(name);
    }

    @Override
    public long getLastUpdated() {
        return getAdditionalInfo().getLastUpdated();
    }

    @Override
    public void setLastUpdated(long lastUpdated) {
        getAdditionalInfo().setLastUpdated(lastUpdated);
    }

    @Override
    public boolean isIdentical(ItemInfo info) {
        return this.getClass() == info.getClass() &&
                this.lastModified == info.getLastModified() &&
                (ItemInfoUtils.isUpdateCreatedTimestampOnCopyOrMoveEnabled()
                || this.created == info.getCreated()) &&
                this.repoPath.equals(info.getRepoPath()) &&
                this.name.equals(info.getName()) &&
                this.getAdditionalInfo().isIdentical(((InternalItemInfo) info).getAdditionalInfo());
    }

    @Override
    public boolean merge(MutableItemInfo itemInfo) {
        if (this == itemInfo || this.isIdentical(itemInfo)) {
            // They are equal nothing to do
            return false;
        }
        boolean modified = false;
        if (itemInfo.getLastModified() > 0) {
            this.lastModified = itemInfo.getLastModified();
            modified = true;
        }
        if (itemInfo.getCreated() > 0 && itemInfo.getCreated() < getCreated()) {
            this.created = itemInfo.getCreated();
            modified = true;
        }
        modified |= this.getAdditionalInfo().merge(((InternalItemInfo) itemInfo).getAdditionalInfo());
        return modified;
    }

    @Override
    public int compareTo(@Nonnull ItemInfo item) {
        return getName().compareTo(item.getName());
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        ItemInfoImpl info = (ItemInfoImpl) o;
        return repoPath.equals(info.repoPath);
    }

    @Override
    public int hashCode() {
        return repoPath.hashCode();
    }

    @Override
    public String toString() {
        return "ItemInfo{" +
                "repoPath=" + repoPath +
                ", created=" + created +
                ", lastModified=" + lastModified +
                '}';
    }

    @XmlType
    @XmlAccessorType(XmlAccessType.FIELD)
    public static class RepoPathWrapper {
        private String repoKey;
        private String path;
        private boolean folder;
    }

    public static class RepoPathAdapter extends XmlAdapter<RepoPathWrapper, RepoPath> {

        @Override
        public RepoPath unmarshal(RepoPathWrapper wrapper) throws Exception {
            return new RepoPathImpl(wrapper.repoKey, wrapper.path, wrapper.folder);
        }

        @Override
        public RepoPathWrapper marshal(RepoPath repoPath) throws Exception {
            RepoPathWrapper wrapper = new RepoPathWrapper();
            wrapper.repoKey = repoPath.getRepoKey();
            wrapper.path = repoPath.getPath();
            wrapper.folder = repoPath.isFolder();
            return wrapper;
        }
    }
}
