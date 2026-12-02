// 역할: 와일드카드 토큰과 단어 목록 묶음(원격 전송에도 쓰이는 공통 모델)을 정의합니다.
package com.example.gemgemgen.wildcard.domain

data class WildcardSet(
    val token: String,
    val fileName: String,
    val items: List<String>
)
