// 역할: 6개 기본 변주 방향 칩과 카테고리 조합에 맞춰 구조화된 프롬프트 규칙(유지·변경·금지·길이·예시)과 화면 표시용 방향 요약을 생성합니다.
package com.example.gemgemgen.analysis.domain

object AnalysisDefaultDirectionId {
    const val SAME_LINEAGE_OTHER_KIND = "same-lineage-other-kind"
    const val OTHER_LINEAGE = "other-lineage"
    const val COLOR_MATERIAL_ONLY = "color-material-only"
    const val DETAIL_ADD = "detail-add"
    const val ACCENT_PROP_ADD = "accent-prop-add"
    const val LENGTH_ONLY = "length-only"
}

data class AnalysisDirectionPromptSpec(
    val id: String,
    val title: String,
    val keep: String,
    val change: String,
    val forbidden: String,
    val lengthRule: String,
    val example: String,
    val summaryKo: String
)

object AnalysisDirectionPromptPolicy {
    fun isDefaultDirection(directionId: String?): Boolean {
        return directionId != null && AnalysisDefaultDirections.findById(directionId) != null
    }

    fun resolveSpec(
        directionId: String,
        category: AnalysisCategory
    ): AnalysisDirectionPromptSpec? {
        return when (directionId) {
            AnalysisDefaultDirectionId.SAME_LINEAGE_OTHER_KIND -> sameLineageSpec(category)
            AnalysisDefaultDirectionId.OTHER_LINEAGE -> otherLineageSpec(category)
            AnalysisDefaultDirectionId.COLOR_MATERIAL_ONLY -> colorMaterialOnlySpec(category)
            AnalysisDefaultDirectionId.DETAIL_ADD -> detailAddSpec(category)
            AnalysisDefaultDirectionId.ACCENT_PROP_ADD -> accentPropAddSpec(category)
            AnalysisDefaultDirectionId.LENGTH_ONLY -> lengthOnlySpec(category)
            else -> null
        }
    }

    /**
     * 선택된 칩(기본 또는 사용자 칩)을 2단계/1단계 프롬프트용 지시 블록으로 변환한다.
     * 기본 칩은 카테고리 맞춤 구조화 규칙(KEEP/CHANGE/FORBIDDEN/LENGTH/EXAMPLE)으로 출력한다.
     */
    fun formatDirectionBlock(
        direction: AnalysisDirection?,
        category: AnalysisCategory,
        count: Int = 1,
        hasCustomHint: Boolean = false
    ): String? {
        if (direction == null) return null
        val spec = resolveSpec(direction.id, category)
            ?: return buildString {
                appendLine("Selected preset: \"${direction.title}\"")
                append("- Instruction: \"${direction.hint.replace("\"", "'")}\"")
            }

        val distributionNote = if (
            direction.id == AnalysisDefaultDirectionId.OTHER_LINEAGE &&
            count > 1 &&
            !hasCustomHint
        ) {
            "\n- DISTRIBUTION: Spread the $count candidates across multiple distinct realistic lineages rather than clustering all candidates into one lineage."
        } else {
            ""
        }

        return buildString {
            appendLine("Selected preset: \"${spec.title}\"")
            appendLine("- KEEP: ${spec.keep}")
            appendLine("- CHANGE/ADD: ${spec.change}")
            appendLine("- FORBIDDEN: ${spec.forbidden}")
            appendLine("- LENGTH: ${spec.lengthRule}")
            append("- EXAMPLE: ${spec.example}")
            append(distributionNote)
        }
    }

    /**
     * 일반 카테고리에서 1단계 마스킹 캐시를 재사용할 때 화면("방향: ...")에 즉시 보여줄 한국어 요약을 생성한다.
     */
    fun buildDisplayGoal(
        category: AnalysisCategory,
        selectedDirection: AnalysisDirection?,
        customHint: String,
        fallbackGoal: String
    ): String {
        val cleanCustom = customHint.trim()
        val presetSummary = selectedDirection?.let { direction ->
            resolveSpec(direction.id, category)?.summaryKo
                ?: "${direction.title} (${direction.hint})"
        }.orEmpty()

        return when {
            presetSummary.isNotBlank() && cleanCustom.isNotBlank() ->
                "$presetSummary · 추가 요청: $cleanCustom"
            presetSummary.isNotBlank() ->
                presetSummary
            cleanCustom.isNotBlank() ->
                "${category.label} 구간을 '$cleanCustom' 요청에 맞게 변주"
            else ->
                fallbackGoal.trim().ifBlank { AnalysisCategoryRules.ruleFor(category).goal }
        }
    }

    private fun sameLineageSpec(category: AnalysisCategory): AnalysisDirectionPromptSpec {
        val domain = categoryAdaptation(
            category = category,
            clothing = CategorySlice(
                keep = "Keep the same style family, mood, and TPO as the original outfit.",
                change = "Swap each core garment 1:1 to a different sub-type/kind and adjacent color or fabric within the same style family.",
                forbidden = "Do NOT jump to a different style lineage or pile on unrelated ornaments/accessories.",
                example = "'흰 크롭티, 청바지' -> '베이지 크롭 나시, 데님 미니스커트' / '스트라이프 링거티, 와이드 카고팬츠'"
            ),
            location = CategorySlice(
                keep = "Keep the same place category, atmosphere, and realism level as the original location.",
                change = "Swap to a different specific sub-type of space and layout within the same location family.",
                forbidden = "Do NOT jump to an unrelated setting genre or alter the subject/clothing.",
                example = "'햇살 드는 우드 톤 카페 창가' -> '테라스가 보이는 베이커리 바 테이블' / '벽돌 벽면의 작은 로스터리 코너석'"
            ),
            composition = CategorySlice(
                keep = "Keep the same general framing family and visual intent (e.g., portrait intimacy or full-scene scale).",
                change = "Swap to a different framing angle, crop boundary, or camera height within the same compositional family.",
                forbidden = "Do NOT jump to an extreme unrelated perspective or alter subject appearance/outfit.",
                example = "'가슴 위 정면 아이레벨 클로즈업' -> '어깨선 기준 살짝 사선 아이레벨 바스트샷'"
            ),
            cameraTexture = CategorySlice(
                keep = "Keep the same overall photographic/rendering medium and mood family.",
                change = "Swap to a different optical texture, grain density, contrast curve, or light quality within that same look family.",
                forbidden = "Do NOT switch to an unrelated visual medium (e.g., realistic photo to 3D cartoon) or invent camera brand names.",
                example = "'부드러운 자연광의 35mm 필름 질감' -> '약간 거친 입자와 따뜻한 하이라이트 롤오프의 아날로그 스냅 질감'"
            ),
            pose = CategorySlice(
                keep = "Keep the same overall posture family and energy level (e.g., relaxed standing, seated, dynamic).",
                change = "Swap to a different specific body angle, arm/hand placement, or weight shift within that same posture family.",
                forbidden = "Do NOT switch to a totally different body state (e.g., calm standing to jumping) or change outfit/location.",
                example = "'주머니에 한 손을 넣고 정면을 보며 선 자세' -> '팔짱을 가볍게 끼고 체중을 한쪽 다리에 실어 비스듬히 선 자세'"
            ),
            expression = CategorySlice(
                keep = "Keep the same emotional family and mood polarity as the original expression.",
                change = "Swap to a different specific eye/mouth/gaze nuance within that same mood family.",
                forbidden = "Do NOT flip to an opposite emotion or change hair/makeup/outfit.",
                example = "'입꼬리를 살짝 올린 부드러운 미소' -> '눈웃음을 띠며 살짝 고개를 기울인 온화한 미소'"
            ),
            hairstyle = CategorySlice(
                keep = "Keep the same overall vibe and general length tier as the original hairstyle.",
                change = "Swap to a different cut, bang style, parting, or wave/updo sub-type within that same vibe family.",
                forbidden = "Do NOT jump to a completely contrasting style family or alter face/clothing.",
                example = "'긴 생머리, 시스루 뱅' -> '긴 레이어드 C컬 웨이브, 사이드 뱅'"
            ),
            appearance = CategorySlice(
                keep = "Keep the same overall impression family and age/vibe tier.",
                change = "Swap to a different combination of facial features, brow/jawline contours, or grooming sub-type within that same vibe.",
                forbidden = "Do NOT jump to an unrelated archetype or alter clothing/pose/background.",
                example = "'날렵한 턱선과 또렷한 눈매의 깔끔한 인상' -> '직선적인 눈썹과 단정한 콧대의 담백한 인상'"
            ),
            freeEdit = CategorySlice(
                keep = "Keep the same overall concept, mood, and style family of the original prompt.",
                change = "Replace the targeted element(s) with a different sub-type within the same family while applying minimal coordinated edits.",
                forbidden = "Do NOT shift to an unrelated genre or rewrite untouched passages.",
                example = "같은 무드 안에서 핵심 대상을 비슷한 계열의 다른 종류로 교체"
            )
        )
        return AnalysisDirectionPromptSpec(
            id = AnalysisDefaultDirectionId.SAME_LINEAGE_OTHER_KIND,
            title = "같은계열 다른 종류",
            keep = domain.keep,
            change = domain.change,
            forbidden = domain.forbidden,
            lengthRule = "Keep each candidate close to the original target segment's concise length and sentence structure.",
            example = domain.example,
            summaryKo = "${category.label} 구간을 같은 계열·분위기 안의 다른 종류로 변주"
        )
    }

    private fun otherLineageSpec(category: AnalysisCategory): AnalysisDirectionPromptSpec {
        val domain = categoryAdaptation(
            category = category,
            clothing = CategorySlice(
                keep = "Keep the corresponding pairing structure and grounded realism of the original outfit.",
                change = "Shift the style lineage to distinctly different realistic fashion families (e.g., office/formal, sporty/athleisure, chic/minimal, romantic/feminine, preppy, street).",
                forbidden = "Do NOT stay in the same casual/base lineage, and do NOT jump to unrealistic fantasy costumes unless explicitly requested.",
                example = "'흰 크롭티, 청바지' -> '흰 셔츠, 슬랙스' / '집업 트랙탑, 바이커 쇼츠' / '블랙 트위드 재킷, 미디 스커트'"
            ),
            location = CategorySlice(
                keep = "Keep grounded realism and natural compatibility with the subject.",
                change = "Shift to distinctly different realistic place categories (e.g., cafe -> modern office lobby, urban rooftop, botanical conservatory, art gallery, coastal promenade).",
                forbidden = "Do NOT stay in the same place type or jump to surreal/sci-fi worlds unless explicitly requested.",
                example = "'햇살 드는 우드 톤 카페 창가' -> '통유리창이 있는 모던 미술관 복도' / '노을 지는 도심 루프탑 난간'"
            ),
            composition = CategorySlice(
                keep = "Keep visual coherence and clearly defined visible boundaries.",
                change = "Shift to distinctly different framing/camera lineages (e.g., eye-level close-up -> low-angle wide full-body, high-angle diagonal medium shot, compressed telephoto candid).",
                forbidden = "Do NOT repeat the same camera height/distance family or omit newly exposed boundary details.",
                example = "'가슴 위 정면 아이레벨 클로즈업' -> '무릎 아래에서 올려다본 로우 앵글 전신 샷'"
            ),
            cameraTexture = CategorySlice(
                keep = "Keep observable physical lighting and optical description without fabricated gear names.",
                change = "Shift to distinctly different visual/lighting lineages (e.g., soft daylight film -> crisp high-contrast studio editorial, moody tungsten cinematic, cool overcast documentary).",
                forbidden = "Do NOT stay in the same lighting/texture family or rely on abstract mood adjectives alone.",
                example = "'부드러운 자연광의 35mm 필름 질감' -> '선명한 윤곽과 강한 명암 대비의 스튜디오 화보 조명 질감'"
            ),
            pose = CategorySlice(
                keep = "Keep natural human anatomy and physical plausibility with the scene.",
                change = "Shift to distinctly different posture families (e.g., standing -> seated leaning forward, mid-stride walking turn, leaning against a wall/railing).",
                forbidden = "Do NOT repeat the same static posture family or alter unrelated clothing/location.",
                example = "'정면을 보고 서 있는 자세' -> '난간에 팔꿈치를 기대고 고개를 살짝 돌린 자세'"
            ),
            expression = CategorySlice(
                keep = "Keep natural, observable eye/mouth/gaze cues.",
                change = "Shift to distinctly different emotional/expression families (e.g., gentle smile -> cool composed gaze, playful smirk, surprised wide-eyed look, pensive downward glance).",
                forbidden = "Do NOT stay in the same smile/emotion family or alter hair/makeup/outfit.",
                example = "'입꼬리를 살짝 올린 부드러운 미소' -> '입술을 다물고 카메라를 또렷하게 응시하는 시크한 무표정'"
            ),
            hairstyle = CategorySlice(
                keep = "Keep natural hair realism and compatibility with the subject.",
                change = "Shift to distinctly different hairstyle families (e.g., long straight -> sleek chin-length bob, high messy bun, voluminous hippie perm, half-up braided style).",
                forbidden = "Do NOT stay in the same length/cut family or alter face/clothing.",
                example = "'긴 생머리, 시스루 뱅' -> '턱선 길이의 깔끔한 태슬컷 단발' / '자연스럽게 묶어 올린 하이 번'"
            ),
            appearance = CategorySlice(
                keep = "Keep realistic, observable physical traits.",
                change = "Shift to distinctly different impression/archetype lineages (e.g., soft clean-cut -> rugged sharp-featured, athletic broad-shouldered, classic refined).",
                forbidden = "Do NOT stay in the same impression family or alter outfit/location.",
                example = "'부드러운 눈매의 소년미 있는 인상' -> '짙은 눈썹과 각진 턱선, 짧은 수염이 있는 선 굵은 인상'"
            ),
            freeEdit = CategorySlice(
                keep = "Keep untouched passages intact and preserve realistic coherence.",
                change = "Shift the targeted element(s) to distinctly different realistic style lineages with necessary coordinated edits.",
                forbidden = "Do NOT keep the same lineage or jump to unrealistic fantasy unless requested.",
                example = "원문과 뚜렷하게 다른 현실적 계열로 타겟 요소를 전환"
            )
        )
        return AnalysisDirectionPromptSpec(
            id = AnalysisDefaultDirectionId.OTHER_LINEAGE,
            title = "다른계열",
            keep = domain.keep,
            change = domain.change,
            forbidden = domain.forbidden,
            lengthRule = "Keep each candidate close to the original target segment's concise length and pairing structure.",
            example = domain.example,
            summaryKo = "${category.label} 구간을 원문과 다른 현실적 계열들로 분산 변주"
        )
    }

    private fun colorMaterialOnlySpec(category: AnalysisCategory): AnalysisDirectionPromptSpec {
        val domain = categoryAdaptation(
            category = category,
            clothing = CategorySlice(
                keep = "Keep the exact same garment types, silhouette, cut, and item count as the original.",
                change = "Change ONLY the colors, color tones, patterns, fabrics, and surface textures of those exact items.",
                forbidden = "Do NOT swap any garment to a different kind (e.g., jeans to skirt), and do NOT add new accessories, props, or extra items.",
                example = "'흰 크롭티, 청바지' -> '차콜 골지 크롭티, 워싱 블랙 데님 청바지' / '파스텔 핑크 코튼 크롭티, 크림 코듀로이 바지'"
            ),
            location = CategorySlice(
                keep = "Keep the exact same space type, architecture, and object layout.",
                change = "Change ONLY the color palette, wall/floor/furniture materials, and surface finishes.",
                forbidden = "Do NOT move to a different place type or add/remove major architectural structures.",
                example = "'우드 톤 카페 창가' -> '노출 콘크리트와 브러시드 스틸 마감의 모노톤 카페 창가'"
            ),
            composition = CategorySlice(
                keep = "Keep the exact same camera angle, distance, crop boundary, and subject placement.",
                change = "Shift ONLY tonal contrast, foreground/background color separation, or surface light-reflection emphasis within the frame.",
                forbidden = "Do NOT change camera height, tilt, crop scope, or perspective.",
                example = "'가슴 위 정면 클로즈업' -> '동일한 가슴 위 정면 클로즈업, 배경 톤을 어둡게 눌러 피사체 대비 강조'"
            ),
            cameraTexture = CategorySlice(
                keep = "Keep the exact same lighting direction and depth-of-field structure.",
                change = "Change ONLY color temperature, color grading palette, film grain texture, and surface sheen/matte finish.",
                forbidden = "Do NOT change scene location, framing, or subject.",
                example = "'따뜻한 자연광 필름 질감' -> '차가운 청록 틴트와 미세한 매트 입자의 필름 질감'"
            ),
            pose = CategorySlice(
                keep = "Keep the exact same posture, body angle, and limb positions.",
                change = "Adjust ONLY subtle tension/relaxation texture and surface contact feel without changing the pose structure.",
                forbidden = "Do NOT change standing/sitting state, arm/leg placement, or gaze direction.",
                example = "'벽에 기대어 선 자세' -> '힘을 더 빼고 벽면에 부드럽게 기대어 선 동일한 자세'"
            ),
            expression = CategorySlice(
                keep = "Keep the exact same expression type and gaze direction.",
                change = "Adjust ONLY subtle skin/lip tone impression or micro-intensity nuance of that exact expression.",
                forbidden = "Do NOT switch to a different emotion or change gaze direction.",
                example = "'부드러운 미소' -> '조금 더 따뜻하고 은은한 톤의 부드러운 미소'"
            ),
            hairstyle = CategorySlice(
                keep = "Keep the exact same haircut, length, bangs, parting, and wave structure.",
                change = "Change ONLY hair color, tone/highlights, and hair texture (glossy, matte, airy, wet-look).",
                forbidden = "Do NOT change hair length, bangs, or cut type, and do NOT add hair accessories.",
                example = "'긴 생머리, 시스루 뱅' -> '애쉬 브라운 컬러의 윤기 흐르는 긴 생머리, 시스루 뱅'"
            ),
            appearance = CategorySlice(
                keep = "Keep the exact same facial structure, build, and feature proportions.",
                change = "Change ONLY skin tone/texture finish and hair/brow color tone.",
                forbidden = "Do NOT alter facial bone structure, age, clothing, or pose.",
                example = "'깔끔한 피부의 단정한 인상' -> '건강하게 그을린 피부톤과 자연스러운 피부결의 단정한 인상'"
            ),
            freeEdit = CategorySlice(
                keep = "Keep the exact same objects, structure, and composition of the targeted segment.",
                change = "Modify ONLY colors, tones, fabrics, or surface materials of the targeted elements.",
                forbidden = "Do NOT swap object types or add new props/items.",
                example = "대상 요소의 형태와 종류는 유지하고 색상·재질·질감만 변경"
            )
        )
        return AnalysisDirectionPromptSpec(
            id = AnalysisDefaultDirectionId.COLOR_MATERIAL_ONLY,
            title = "색상·소재만 변경",
            keep = domain.keep,
            change = domain.change,
            forbidden = domain.forbidden,
            lengthRule = "Keep each candidate close to the original target segment length.",
            example = domain.example,
            summaryKo = "${category.label} 구간의 종류·구조는 유지하고 색상·소재·질감만 변경"
        )
    }

    private fun detailAddSpec(category: AnalysisCategory): AnalysisDirectionPromptSpec {
        val domain = categoryAdaptation(
            category = category,
            clothing = CategorySlice(
                keep = "Keep the exact original garment items/nouns as the base.",
                change = "Enrich each existing garment itself with concrete visual details: prints/graphics, embroidery, stitching, washing, neckline/sleeve cut, hem/slit, or tailored fit.",
                forbidden = "Do NOT replace the base garments with different garment types; keep focus on intrinsic garment details rather than adding separate carried props.",
                example = "'흰 크롭티, 청바지' -> '전면에 빈티지 레터링이 프린팅된 스퀘어넥 흰 크롭티, 무릎 워싱과 밑단 트임이 들어간 로우라이즈 청바지'"
            ),
            location = CategorySlice(
                keep = "Keep the exact original location type and layout as the base.",
                change = "Enrich the existing surfaces and architectural features with concrete visual details (textures, wood grain, window light patterns, wall moldings, floor seams).",
                forbidden = "Do NOT change the location type or alter the subject.",
                example = "'우드 톤 카페 창가' -> '나뭇결이 드러나는 오크 테이블과 격자 창살 너머 햇빛 그림자가 드리운 우드 톤 카페 창가'"
            ),
            composition = CategorySlice(
                keep = "Keep the exact original framing/angle intent as the base.",
                change = "Specify concrete framing details: exact crop line, headroom/side margins, foreground-midground-background separation, and perspective lines.",
                forbidden = "Do NOT reverse the original camera angle or framing family.",
                example = "'상반신 정면 샷' -> '허리선에서 깔끔하게 크롭되고 머리 위 여백을 좁힌 정면 아이레벨 상반신 샷, 배경이 부드럽게 분리된 구도'"
            ),
            cameraTexture = CategorySlice(
                keep = "Keep the exact original lighting/texture style as the base.",
                change = "Enrich with concrete optical cues: shadow edge softness, highlight roll-off, grain fineness, depth-of-field separation, and subtle color cast.",
                forbidden = "Do NOT invent fake camera/lens model names or change the lighting mood.",
                example = "'자연광 필름 질감' -> '부드러운 그림자 경계와 은은한 하이라이트 감쇄, 미세한 필름 입자가 살아 있는 자연광 질감'"
            ),
            pose = CategorySlice(
                keep = "Keep the exact original base posture.",
                change = "Enrich with concrete physical alignment details: shoulder tilt, head angle, finger/wrist placement, weight distribution, and torso twist.",
                forbidden = "Do NOT change the base posture type (e.g., sitting to standing).",
                example = "'의자에 앉아 정면을 보는 자세' -> '등받이에 가볍게 기대어 앉아 한쪽 다리를 겹치고 턱을 손끝에 살짝 괸 채 정면을 보는 자세'"
            ),
            expression = CategorySlice(
                keep = "Keep the exact original base expression.",
                change = "Enrich with concrete observable cues: eye crinkles, brow relaxation, lip parting, chin tilt, and gaze focus.",
                forbidden = "Do NOT switch to a different emotion or rely on abstract emotion labels alone.",
                example = "'부드러운 미소' -> '눈꼬리가 자연스럽게 접히고 입술 끝이 살짝 올라간 채 카메라를 정면으로 응시하는 부드러운 미소'"
            ),
            hairstyle = CategorySlice(
                keep = "Keep the exact original hairstyle type and length.",
                change = "Enrich with concrete styling details: strand texture, curl tightness, root volume, bang density, layering, and sheen.",
                forbidden = "Do NOT switch to a different haircut or length.",
                example = "'긴 웨이브 머리' -> '정수리 볼륨을 살리고 광대선부터 굵은 S컬이 자연스럽게 흘러내리는 윤기 있는 긴 웨이브 머리'"
            ),
            appearance = CategorySlice(
                keep = "Keep the exact original impression and archetype.",
                change = "Enrich with concrete observable facial/grooming details: brow shape, lash/eye contour, nose bridge, jawline definition, skin texture.",
                forbidden = "Do NOT change the person's core archetype or alter clothing/pose.",
                example = "'또렷한 이목구비의 단정한 인상' -> '짙고 정돈된 직선 눈썹, 깊고 선명한 눈매, 깔끔하게 정돈된 턱선과 매끈한 피부결의 단정한 인상'"
            ),
            freeEdit = CategorySlice(
                keep = "Keep the original targeted elements as the base.",
                change = "Attach concrete, observable visual details directly to those existing elements.",
                forbidden = "Do NOT replace the base elements or alter untouched passages.",
                example = "원본 요소는 유지하고 표면·형태·디테일 묘사를 구체화"
            )
        )
        return AnalysisDirectionPromptSpec(
            id = AnalysisDefaultDirectionId.DETAIL_ADD,
            title = "디테일 추가",
            keep = domain.keep,
            change = domain.change,
            forbidden = domain.forbidden,
            lengthRule = "Allow the length to expand naturally to express the added visual details clearly.",
            example = domain.example,
            summaryKo = "${category.label} 구간의 원본 요소는 유지하고 시각적 디테일을 구체화"
        )
    }

    private fun accentPropAddSpec(category: AnalysisCategory): AnalysisDirectionPromptSpec {
        val domain = categoryAdaptation(
            category = category,
            clothing = CategorySlice(
                keep = "Keep the exact original main garments intact as the base.",
                change = "Add 1-2 cohesive accent items, accessories, props, or light layering pieces (e.g., thin leather belt, silver necklace, shoulder bag, sunglasses, cap, draped cardigan).",
                forbidden = "Do NOT remove or replace the original main garments, and do NOT overcrowd with too many competing accessories.",
                example = "'흰 크롭티, 청바지' -> '흰 크롭티, 청바지에 얇은 블랙 가죽 벨트와 실버 체인 목걸이, 미니 숄더백 매치'"
            ),
            location = CategorySlice(
                keep = "Keep the exact original space type and main architecture intact.",
                change = "Add 1-2 fitting accent props or foreground/background focal objects (e.g., ceramic coffee cup, open hardcover book, potted olive tree, warm table lamp).",
                forbidden = "Do NOT replace the location itself or clutter the whole scene.",
                example = "'우드 톤 카페 창가' -> '우드 톤 카페 창가, 테이블 위 아이스 라떼 잔과 작은 유리 화병 포인트'"
            ),
            composition = CategorySlice(
                keep = "Keep the exact original framing, angle, and subject crop intact.",
                change = "Add a subtle foreground/edge framing element or depth prop (e.g., soft out-of-focus foliage edge, glass reflection, doorway frame) to add depth.",
                forbidden = "Do NOT change the camera angle, distance, or crop boundary.",
                example = "'상반신 정면 샷' -> '전경 한쪽에 부드럽게 흐려진 나뭇잎 프레임이 살짝 걸친 상반신 정면 샷'"
            ),
            cameraTexture = CategorySlice(
                keep = "Keep the exact original base lighting and texture intact.",
                change = "Add 1-2 distinct optical/light accent effects (e.g., soft rim light, subtle lens flare, dappled window shadow pattern, bokeh light orbs).",
                forbidden = "Do NOT replace the base lighting mood or invent camera brand names.",
                example = "'자연광 필름 질감' -> '머리카락 가장자리에 은은한 림라이트와 부드러운 보케 빛망울이 더해진 자연광 필름 질감'"
            ),
            pose = CategorySlice(
                keep = "Keep the exact original base posture intact.",
                change = "Add a natural hand/prop interaction or subtle accent gesture (e.g., holding a coffee cup, adjusting sunglasses, resting a hand on a bag strap, tucking hair behind the ear).",
                forbidden = "Do NOT replace the base posture type.",
                example = "'정면을 보고 서 있는 자세' -> '한 손으로 숄더백 스트랩을 가볍게 잡은 채 정면을 보고 서 있는 자세'"
            ),
            expression = CategorySlice(
                keep = "Keep the exact original base expression intact.",
                change = "Add a subtle visual accent around the expression (e.g., slight wink, hand resting near cheek, holding a rim of sunglasses, catching soft eye catchlight).",
                forbidden = "Do NOT replace the core emotional tone of the expression.",
                example = "'부드러운 미소' -> '눈동자에 또렷한 캐치라이트가 맺히고 한 손끝을 턱 옆에 가볍게 댄 부드러운 미소'"
            ),
            hairstyle = CategorySlice(
                keep = "Keep the exact original haircut, length, and color intact.",
                change = "Add 1-2 fitting hair accessories or styling accents (e.g., satin ribbon, tortoiseshell claw clip, slim metal hairpin, headband).",
                forbidden = "Do NOT change the base haircut, length, or color.",
                example = "'긴 생머리, 시스루 뱅' -> '한쪽 귀 옆에 얇은 실버 헤어핀으로 포인트를 준 긴 생머리, 시스루 뱅'"
            ),
            appearance = CategorySlice(
                keep = "Keep the exact original facial features and build intact.",
                change = "Add 1-2 subtle styling/grooming accents (e.g., slim metal-frame glasses, small silver stud earring, wristwatch glance).",
                forbidden = "Do NOT alter the core facial structure or base clothing.",
                example = "'단정한 인상' -> '얇은 실버 테 안경으로 포인트를 준 단정한 인상'"
            ),
            freeEdit = CategorySlice(
                keep = "Keep the original targeted elements intact.",
                change = "Add 1-2 cohesive accent items, accessories, or scene props that elevate the targeted area.",
                forbidden = "Do NOT delete or swap the original main elements.",
                example = "원본 요소를 유지한 채 어울리는 포인트 소품·악세서리 1~2개 추가"
            )
        )
        return AnalysisDirectionPromptSpec(
            id = AnalysisDefaultDirectionId.ACCENT_PROP_ADD,
            title = "포인트·소품 추가",
            keep = domain.keep,
            change = domain.change,
            forbidden = domain.forbidden,
            lengthRule = "Allow the length to expand naturally to include the added accent item(s) or prop(s).",
            example = domain.example,
            summaryKo = "${category.label} 구간의 원본 베이스에 어울리는 포인트·소품 추가"
        )
    }

    private fun lengthOnlySpec(category: AnalysisCategory): AnalysisDirectionPromptSpec {
        val domain = categoryAdaptation(
            category = category,
            clothing = CategorySlice(
                keep = "Keep the exact same garments, colors, and meaning as the original segment.",
                change = "Rewrite those exact same elements into noticeably longer, fuller, more descriptive phrasing.",
                forbidden = "Do NOT invent any new items, prints, graphics, ornaments, accessories, or extra details not present in the original.",
                example = "'흰 크롭티, 청바지' -> '깔끔한 흰색 톤의 짧은 크롭 티셔츠 상의와 기본 푸른 데님 소재의 청바지를 자연스럽게 매치한 착장'"
            ),
            location = CategorySlice(
                keep = "Keep the exact same location, structure, and existing elements.",
                change = "Expand the wording of those exact same spatial elements into fuller, clearer descriptive phrasing.",
                forbidden = "Do NOT invent new props, furniture, or a different place.",
                example = "'우드 톤 카페 창가' -> '따뜻한 우드 톤으로 마감된 카페 내부의 창가 자리 공간'"
            ),
            composition = CategorySlice(
                keep = "Keep the exact same camera angle, distance, and crop.",
                change = "Expand the existing framing description into fuller, unambiguous wording describing that exact same frame.",
                forbidden = "Do NOT change camera angle, distance, or add new framing objects.",
                example = "'상반신 정면 샷' -> '피사체의 상반신을 정면에서 안정적으로 담아낸 아이레벨 프레이밍 구도'"
            ),
            cameraTexture = CategorySlice(
                keep = "Keep the exact same lighting, color tone, and texture qualities.",
                change = "Expand the description of those exact same optical/texture traits into fuller phrasing.",
                forbidden = "Do NOT add new lighting effects (flares, bokeh) or invent camera gear names.",
                example = "'자연광 필름 질감' -> '부드럽게 퍼지는 자연광 아래 은은한 아날로그 필름 입자감이 살아 있는 화면 질감'"
            ),
            pose = CategorySlice(
                keep = "Keep the exact same body posture, limb positions, and gaze.",
                change = "Expand the wording of that exact same posture into fuller, natural prose.",
                forbidden = "Do NOT add new hand gestures, props, or change the posture.",
                example = "'정면을 보고 서 있는 자세' -> '상체를 곧게 펴고 정면을 향해 자연스럽게 서 있는 기본 입식 자세'"
            ),
            expression = CategorySlice(
                keep = "Keep the exact same expression and gaze.",
                change = "Expand the wording of that exact same expression into fuller, clear phrasing.",
                forbidden = "Do NOT add new emotions, hand gestures, or accessories.",
                example = "'부드러운 미소' -> '입가에 잔잔하고 편안한 온기가 감도는 자연스럽고 부드러운 미소'"
            ),
            hairstyle = CategorySlice(
                keep = "Keep the exact same haircut, length, bangs, and color.",
                change = "Expand the description of that exact same hairstyle into fuller phrasing.",
                forbidden = "Do NOT add hair accessories, new curls, or different colors.",
                example = "'긴 생머리, 시스루 뱅' -> '가볍게 이마가 비치는 시스루 뱅 앞머리와 어깨 아래로 길게 곧게 떨어지는 생머리 스타일'"
            ),
            appearance = CategorySlice(
                keep = "Keep the exact same facial features, build, and grooming.",
                change = "Expand the wording of those exact same traits into fuller phrasing.",
                forbidden = "Do NOT invent new accessories, scars, facial hair, or clothing.",
                example = "'단정한 인상' -> '전체적으로 균형 잡히고 깔끔하게 정돈된 차분하고 단정한 인상'"
            ),
            freeEdit = CategorySlice(
                keep = "Keep the exact same subject, items, and meaning of the targeted passage.",
                change = "Expand only the phrasing length and descriptive fullness of the existing elements.",
                forbidden = "Do NOT invent new items, props, or details not in the original.",
                example = "원본 요소와 의미는 그대로 두고 표현 분량만 풍성하게 확장"
            )
        )
        return AnalysisDirectionPromptSpec(
            id = AnalysisDefaultDirectionId.LENGTH_ONLY,
            title = "분량 추가",
            keep = domain.keep,
            change = domain.change,
            forbidden = domain.forbidden,
            lengthRule = "Make each candidate noticeably longer and fuller than the original target segment purely through richer phrasing of the existing elements.",
            example = domain.example,
            summaryKo = "${category.label} 구간의 원본 요소는 유지하고 표현 분량만 풍성하게 확장"
        )
    }

    private data class CategorySlice(
        val keep: String,
        val change: String,
        val forbidden: String,
        val example: String
    )

    private fun categoryAdaptation(
        category: AnalysisCategory,
        clothing: CategorySlice,
        location: CategorySlice,
        composition: CategorySlice,
        cameraTexture: CategorySlice,
        pose: CategorySlice,
        expression: CategorySlice,
        hairstyle: CategorySlice,
        appearance: CategorySlice,
        freeEdit: CategorySlice
    ): CategorySlice = when (category) {
        AnalysisCategory.WOMEN_CLOTHING, AnalysisCategory.MEN_CLOTHING -> clothing
        AnalysisCategory.LOCATION -> location
        AnalysisCategory.COMPOSITION -> composition
        AnalysisCategory.CAMERA_TEXTURE -> cameraTexture
        AnalysisCategory.WOMEN_POSE, AnalysisCategory.MEN_POSE -> pose
        AnalysisCategory.WOMEN_EXPRESSION -> expression
        AnalysisCategory.WOMEN_HAIRSTYLE -> hairstyle
        AnalysisCategory.MEN_APPEARANCE -> appearance
        AnalysisCategory.FREE_EDIT -> freeEdit
    }
}
