package com.orka.app

import com.orka.core.model.AlarmRegistrar
import com.orka.core.model.ModelInstaller
import com.orka.core.model.SettingsRepository
import com.orka.core.model.TaskRepository
import com.orka.data.parser.LanguageModel
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Debug builds only: lets JVM tests seed and inspect the real singletons behind the UI. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface DebugGraph {
    fun tasks(): TaskRepository
    fun settings(): SettingsRepository
    fun alarms(): AlarmRegistrar
    fun model(): LanguageModel
    fun modelFiles(): ModelInstaller
}
