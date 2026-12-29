package org.ao3reader.core.data.repository

import org.ao3reader.core.data.db.TranslationJobEntity
import org.ao3reader.core.data.db.dao.TranslationDao

class TranslationJobStore(private val translationDao: TranslationDao) {

    suspend fun all(): List<TranslationJobEntity> = translationDao.translationJobs()

    suspend fun get(workId: Long): TranslationJobEntity? = translationDao.translationJob(workId)

    suspend fun save(job: TranslationJobEntity) = translationDao.upsertTranslationJob(job)

    suspend fun delete(workId: Long) = translationDao.deleteTranslationJob(workId)

    suspend fun clear() = translationDao.clearTranslationJobs()

    suspend fun interruptRunning() = translationDao.interruptRunningTranslationJobs()
}
