package app.smallthings.email.cli.weblate

import com.github.ajalt.clikt.core.main
import com.github.ajalt.clikt.core.subcommands
import app.smallthings.email.cli.weblate.command.CreateComponent
import app.smallthings.email.cli.weblate.command.DeleteComponent
import app.smallthings.email.cli.weblate.command.UpdateComponent

fun main(args: Array<String>) = WeblateCli()
    .subcommands(
        UpdateComponent(),
        CreateComponent(),
        DeleteComponent(),
    ).main(args)
