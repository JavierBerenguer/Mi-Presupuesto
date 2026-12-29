package com.mipatrimonio.app.domain.notifications

enum class RevisionProblem { EXAMPLE, SPLIT, COLLISION }

data class TemplateEffect(
    val variables: Map<String, String>,
    val renames: Map<String, String>,
    val problem: RevisionProblem?,
)

data class TemplateRevision(
    val structure: NotificationStructure,
    val rules: List<NotificationRule>,
    val records: List<NotificationRecord>,
) {
    fun example(rule: NotificationRule?): NotificationRecord? =
        records.firstOrNull {
            (rule == null || it.variableKey() == rule.variableKey) &&
                NotificationTemplateMatcher.match(structure.template, it.text) != null
        }

    private fun NotificationRecord.variableKey() = variableText?.let(::normalizeVariable)

    fun effect(exampleId: String, template: NotificationTemplate): TemplateEffect {
        val variables = records.mapNotNull { record ->
            NotificationTemplateMatcher.match(template, record.text)?.let { record.id to it.variableText }
        }.toMap()
        val grouped = records.groupBy { it.variableKey() }
        val renames = mutableMapOf<String, String>()
        val keys = mutableSetOf<String>()
        var problem: RevisionProblem? = null
        for (rule in rules) {
            val names = grouped[rule.variableKey].orEmpty().mapNotNull { variables[it.id] }
                .distinctBy(::normalizeVariable)
            if (names.size > 1) problem = RevisionProblem.SPLIT
            val name = names.firstOrNull()
            val key = name?.let(::normalizeVariable) ?: rule.variableKey
            if (key != rule.variableKey && name != null) renames[rule.id] = name
            if (!keys.add(key)) problem = RevisionProblem.COLLISION
        }
        if (exampleId !in variables) problem = RevisionProblem.EXAMPLE
        return TemplateEffect(variables, renames, problem)
    }
}
