package com.frankdev.xxxcorevpn

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class ChatConversation(val id:String,val title:String,val lastMessage:String)
data class ChatMessage(val sender:String,val body:String,val createdAt:Long,val admin:Boolean)
data class ChatPresence(val onlineUsers:List<String>,val onlineCount:Int)

object ChatAuthManager {
 private const val BASE="https://frankdev-xxxcore-server.fotsofrancklin020.workers.dev"
 private const val PREFS="xxx_core_chat_secure"
 private const val ALIAS="xxx_core_chat_token_aes"
 fun register(context:Context,username:String,password:String) {
  request("/chat/register",JSONObject().put("username",username).put("password",password),null)
 }
 fun login(context:Context,username:String,password:String) {
  val r=request("/chat/login",JSONObject().put("username",username).put("password",password),null)
  val token=r.optString("token")
  require(r.optString("role")=="chat_user" && token.matches(Regex("[0-9a-f]{64}"))) { "Réponse de connexion invalide." }
  try { save(context,token) } catch(e:Exception) {
   try { request("/chat/logout",JSONObject(),token) } catch(_:Exception) {}
   throw IllegalStateException("Impossible de protéger la session Chat sur cet appareil.",e)
  }
 }
 fun hasSession(context:Context)=load(context)!=null
 fun presence(context:Context):ChatPresence {
  val r=request("/chat/presence",null,token(context))
  val a=r.optJSONArray("online_users") ?: JSONArray()
  val names=(0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.optString("username")?.takeIf { it.isNotBlank() } }
  return ChatPresence(names,r.optInt("online_count",names.size))
 }
 fun conversations(context:Context):List<ChatConversation> {
  val a=request("/chat/conversations",null,token(context)).optJSONArray("conversations") ?: JSONArray()
  return (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { ChatConversation(it.optString("id"),it.optString("title","Conversation"),it.optString("last_message")) } }
 }
 fun open(context:Context,username:String)=request("/chat/conversations",JSONObject().put("username",username),token(context)).getString("conversation_id")
 fun messages(context:Context,id:String):List<ChatMessage> {
  val q=URLEncoder.encode(id,"UTF-8")
  val a=request("/chat/messages?conversation_id=$q",null,token(context)).optJSONArray("messages") ?: JSONArray()
  return (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { ChatMessage(it.optString("sender_username"),it.optString("body"),it.optLong("created_at"),it.optString("sender_role")=="admin") } }
 }
 fun send(context:Context,id:String,message:String) {
  request("/chat/messages",JSONObject().put("conversation_id",id).put("message",message),token(context))
 }
 fun logout(context:Context) {
  val t=load(context) ?: return
  request("/chat/logout",JSONObject(),t)
  context.getSharedPreferences(PREFS,0).edit().clear().commit()
 }
 private fun token(context:Context)=load(context) ?: throw IllegalStateException("Connecte-toi à XXX-CORE Chat.")
 private fun request(path:String,body:JSONObject?,token:String?):JSONObject {
  val c=URL(BASE+path).openConnection() as HttpURLConnection
  try {
   c.requestMethod=if(body==null) "GET" else "POST"
   c.connectTimeout=15000; c.readTimeout=15000
   c.setRequestProperty("Accept","application/json")
   if(token!=null)c.setRequestProperty("Authorization","Bearer $token")
   if(body!=null){c.doOutput=true;c.setRequestProperty("Content-Type","application/json; charset=utf-8");c.outputStream.use{it.write(body.toString().toByteArray(Charsets.UTF_8))}}
   val code=c.responseCode
   val stream=if(code in 200..299)c.inputStream else c.errorStream
   val data=stream?.bufferedReader(Charsets.UTF_8)?.use{it.readText()}.orEmpty()
   val json=try{JSONObject(data)}catch(_:Exception){JSONObject()}
   if(code !in 200..299)throw IllegalStateException(json.optString("error").ifBlank{"Erreur serveur ($code)."})
   return json
  } finally { c.disconnect() }
 }
 @Synchronized private fun key():SecretKey {
  val ks=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
  (ks.getKey(ALIAS,null) as? SecretKey)?.let{return it}
  val gen=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore")
  gen.init(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).build())
  return gen.generateKey()
 }
 @Synchronized private fun save(context:Context,value:String) {
  val cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key())
  val data=cipher.doFinal(value.toByteArray(Charsets.UTF_8))
  check(context.getSharedPreferences(PREFS,0).edit().putString("cipher",Base64.encodeToString(data,Base64.NO_WRAP)).putString("iv",Base64.encodeToString(cipher.iv,Base64.NO_WRAP)).commit())
 }
 @Synchronized private fun load(context:Context):String? {
  val p=context.getSharedPreferences(PREFS,0)
  val data=p.getString("cipher",null) ?: return null
  val iv=p.getString("iv",null) ?: throw IllegalStateException("Session Chat corrompue.")
  val cipher=Cipher.getInstance("AES/GCM/NoPadding")
  cipher.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,Base64.decode(iv,Base64.NO_WRAP)))
  val value=String(cipher.doFinal(Base64.decode(data,Base64.NO_WRAP)),Charsets.UTF_8)
  if(!value.matches(Regex("[0-9a-f]{64}")))throw IllegalStateException("Jeton Chat invalide.")
  return value
 }
}