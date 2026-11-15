/*
 * Wire
 * Copyright (C) 2024 Wire Swiss GmbH
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see http://www.gnu.org/licenses/.
 */
package flavor

object FlavorDimensions {
    const val DEFAULT = "default"
}

sealed class ProductFlavors(
    val buildName: String,
    val appName: String,
    val versionNameSuffix: String = "-${buildName}",
    val dimensions: String = FlavorDimensions.DEFAULT,
    val shareduserId: String = ""
) {
    override fun toString(): String = this.buildName

    object Dev : ProductFlavors("dev", "Nova E²E Dev")

    object Beta : ProductFlavors("beta", "Nova E²E Beta")
    object Alpha : ProductFlavors("alpha", "Nova E²E Alpha")
    object Production : ProductFlavors("prod", "Nova E²E")
    object Fdroid : ProductFlavors(
        buildName = "fdroid",
        appName = "Nova E²E",
        versionNameSuffix = ""
    )

    companion object {
        val all: Collection<ProductFlavors> = setOf(
            Dev,
            Beta,
            Alpha,
            Production,
            Fdroid,
        )
    }
}
