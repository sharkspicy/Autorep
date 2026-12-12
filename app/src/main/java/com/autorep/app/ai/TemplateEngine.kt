package com.autorep.app.ai

import com.autorep.app.data.AppSettings

data class CandidateContext(
    val greetingName: String = "",
    val targetRole: String = "",
    val highlight: String = ""
)

object TemplateEngine {

    /**
     * 将话术中的 {称呼}、{岗位}、{亮点}、{公司}、{HR} 渲染为自然通顺的文本。
     * 若用户未填某项占位符，自动使用温和兜底词，绝不把原始 "{称呼}" 发给候选人。
     */
    fun render(
        template: String,
        candidate: CandidateContext,
        packDefaultRole: String,
        settings: AppSettings
    ): String {
        val greeting = candidate.greetingName.trim()
        val role = candidate.targetRole.trim()
            .ifEmpty { packDefaultRole.trim() }
            .ifEmpty { "核心岗位" }
        val highlight = candidate.highlight.trim()
            .ifEmpty { "相关业务与项目" }
        val company = settings.companyName.trim().ifEmpty { "我们公司" }
        val hr = settings.hrName.trim().ifEmpty { "HR" }

        return template
            .replace("{称呼}", greeting)
            .replace("{岗位}", role)
            .replace("{亮点}", highlight)
            .replace("{公司}", company)
            .replace("{HR}", hr)
            .replace(Regex(" {2,}"), " ")
            .trim()
    }
}
