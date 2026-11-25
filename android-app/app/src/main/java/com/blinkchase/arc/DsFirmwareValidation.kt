package com.blinkchase.arc

import java.io.File

object DsFirmwareValidation {
    /** Advisory only. Do not prevent standard DS fallback boot or alter user files. */
    fun inspect(system: File): String? {
        val findings = BiosManager.BIOS_REGISTRY.filter { it.platform == Platform.DS }.map { req ->
            BiosManager.inspect(req, File(system, req.relativePath))
        }
        val invalid = findings.filter { it.status == BiosManager.BiosStatus.INVALID }
        if (invalid.isEmpty()) return null
        return "Invalid DS system file: " + invalid.joinToString { "system/${it.requirement.fileName}: ${it.detail}" } +
            ". Arc preserved these files. Standard DS BIOS files are optional; startup will continue and the core decides whether it can use replacements. " +
            "If startup fails or stays blank, inspect these files in BIOS Manager. Use Backup & remove to test without them, or import genuine user-supplied dumps."
    }
}
