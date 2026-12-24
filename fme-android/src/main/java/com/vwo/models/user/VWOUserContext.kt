/**
 * Copyright (c) 2024-2026 Wingify Software Pvt. Ltd.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.vwo.models.user

import com.wingify.models.user.WingifyUserContext

/**
 * Represents the context of a VWO user.
 *
 * This class encapsulates information about a user in the context of VWO, including their ID,
 * custom variables, custom attributes, and variation targeting variables.
 *
 * @deprecated Use [com.wingify.models.user.WingifyUserContext] for new integrations.
 */
@Deprecated(
    message = "Use com.wingify.models.user.WingifyUserContext instead",
    replaceWith = ReplaceWith("WingifyUserContext", "com.wingify.models.user.WingifyUserContext"),
)
class VWOUserContext : WingifyUserContext()
