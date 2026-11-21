package com.phoneautopilot.core.agent

import com.phoneautopilot.core.model.ToolArgsSchema
import com.phoneautopilot.core.prompt.ToolCatalogSchemas

internal fun requireToolSchema(name: String): ToolArgsSchema =
    ToolCatalogSchemas.schemaFor(name) ?: error("Missing schema for $name")
