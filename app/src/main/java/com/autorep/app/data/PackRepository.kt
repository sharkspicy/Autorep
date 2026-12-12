package com.autorep.app.data

import kotlinx.coroutines.flow.Flow

class PackRepository(
    private val dao: PackDao,
    private val assetStorage: AssetStorageManager
) {
    val packsFlow: Flow<List<PackWithSteps>> = dao.observeAllPacksWithSteps()

    suspend fun getAllPacks(): List<PackWithSteps> = dao.getAllPacksWithSteps()

    suspend fun getPackById(packId: Long): PackWithSteps? = dao.getPackWithStepsById(packId)

    suspend fun ensureSeedPacksIfEmpty() {
        if (dao.getPackCount() > 0) return

        val techPackId = dao.insertPack(
            IcebreakerPackEntity(
                title = "技术研发岗 · 标准破冰包",
                defaultRole = "高级研发工程师",
                sortOrder = 0
            )
        )
        dao.insertSteps(
            listOf(
                PackStepEntity(
                    packId = techPackId,
                    stepType = StepType.TEXT,
                    textContent = "Hi {称呼}您好！我是{公司}的{HR}，刚刚加上您的微信~ 看到您在{亮点}方向的经验非常契合我们正在推进的核心项目，先把公司的业务与团队介绍发您过目 👇",
                    sortOrder = 0
                ),
                PackStepEntity(
                    packId = techPackId,
                    stepType = StepType.TEXT,
                    textContent = "我们目前在招【{岗位}】，核心技术氛围很纯粹、扁平不内卷。您可以先看下上面的介绍，方便发一份最新 PDF 简历给我，或者咱们简单聊聊您目前看机会的节奏吗？",
                    sortOrder = 1
                )
            )
        )

        val generalPackId = dao.insertPack(
            IcebreakerPackEntity(
                title = "通用岗位 · 轻量破冰包",
                defaultRole = "核心业务岗",
                sortOrder = 1
            )
        )
        dao.insertSteps(
            listOf(
                PackStepEntity(
                    packId = generalPackId,
                    stepType = StepType.TEXT,
                    textContent = "哈喽{称呼}，很高兴认识您！我是{公司}的{HR}。觉得您的过往履历和我们【{岗位}】团队调性非常合拍，发您一份公司与岗位资料方便您快速了解~",
                    sortOrder = 0
                )
            )
        )
    }

    suspend fun savePackWithSteps(
        existingPackId: Long?,
        title: String,
        defaultRole: String,
        steps: List<PackStepEntity>
    ): Long {
        val packId = if (existingPackId == null || existingPackId == 0L) {
            dao.insertPack(
                IcebreakerPackEntity(
                    title = title.trim().ifEmpty { "未命名破冰包" },
                    defaultRole = defaultRole.trim(),
                    updatedAt = System.currentTimeMillis()
                )
            )
        } else {
            val current = dao.getPackWithStepsById(existingPackId)
            // 清理被移除步骤的本地孤立文件
            val newPaths = steps.map { it.localFilePath }.toSet()
            current?.steps?.forEach { oldStep ->
                if (oldStep.localFilePath.isNotBlank() && oldStep.localFilePath !in newPaths) {
                    assetStorage.deleteAssetIfExists(oldStep.localFilePath)
                }
            }
            dao.updatePack(
                IcebreakerPackEntity(
                    id = existingPackId,
                    title = title.trim().ifEmpty { "未命名破冰包" },
                    defaultRole = defaultRole.trim(),
                    sortOrder = current?.pack?.sortOrder ?: 0,
                    updatedAt = System.currentTimeMillis()
                )
            )
            dao.deleteStepsByPackId(existingPackId)
            existingPackId
        }

        val normalizedSteps = steps.mapIndexed { index, step ->
            step.copy(
                id = 0,
                packId = packId,
                sortOrder = index
            )
        }
        dao.insertSteps(normalizedSteps)
        return packId
    }

    suspend fun deletePack(packWithSteps: PackWithSteps) {
        packWithSteps.steps.forEach { step ->
            if (step.localFilePath.isNotBlank()) {
                assetStorage.deleteAssetIfExists(step.localFilePath)
            }
        }
        dao.deletePack(packWithSteps.pack)
    }
}
