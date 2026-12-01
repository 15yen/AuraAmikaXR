package com.example.auraamikaxr.ui

internal enum class WorkspacePage { Chat, Vision, Settings, Probe }

internal data class WorkspaceNavigation(
    val page: WorkspacePage = WorkspacePage.Chat,
    val visionVisible: Boolean = true,
) {
    val probeActive get() = page == WorkspacePage.Probe

    fun operationsPage(spatial: Boolean): WorkspacePage =
        if (spatial && page == WorkspacePage.Vision) WorkspacePage.Chat else page

    fun showsVisionPane(spatial: Boolean): Boolean =
        spatial && operationsPage(true) == WorkspacePage.Chat && (visionVisible || page == WorkspacePage.Vision)

    fun canCapture(spatial: Boolean): Boolean =
        if (spatial) showsVisionPane(true) else page == WorkspacePage.Vision

    fun enterFullSpace(): WorkspaceNavigation =
        if (page == WorkspacePage.Vision) copy(page = WorkspacePage.Chat, visionVisible = true) else this

    fun toggleVision(): WorkspaceNavigation =
        if (operationsPage(true) == WorkspacePage.Chat) {
            copy(page = WorkspacePage.Chat, visionVisible = !showsVisionPane(true))
        } else this
}
