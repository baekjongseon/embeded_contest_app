package com.example.pcbridge

import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

// 싱글톤 객체 (어디서든 바로 불러쓸 수 있음)
object RetrofitFactory {
    fun create(baseUrl: String): ApiService {
        val retrofit = Retrofit.Builder()
            .baseUrl(baseUrl)  // 예: "http://192.168.0.23:8000/"
            .addConverterFactory(GsonConverterFactory.create())
            .build()

        return retrofit.create(ApiService::class.java)
    }
}