package com.example.pcbridge

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST

data class PingResp(val ok: Boolean, val msg: String)

data class NotifyReq(val to: String, val text: String)

data class BasicResp(val ok: Boolean, val reason: String? = null)

interface ApiService {
    @GET("/ping")
    suspend fun ping(): Response<PingResp>

    @POST("/message")
    suspend fun send(@Body req: NotifyReq): Response<BasicResp>
}