package com.hfreebuds.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/**
 * Smart noise control may set the mode once per connection, and only until the person picks one:
 * in the app, on the tile or on the earbuds. A pick always wins, also one made just before the
 * earbuds were reached, such as the tile tap that starts the connection.
 */
internal class SmartNoiseTurn(private val allowNative:Boolean=true, private val now: () -> Long) {
    /** [seen] is the mode the earbuds reported first; [claimed] means the automatic mode is being sent. */
    private data class Turn(val address: String, val until: Long, val seen: Int?, val claimed: Boolean = false)

    private val turn = MutableStateFlow<Turn?>(null)
    private var chosenFor: String? = null
    private var chosenAt = 0L


    /** Native receives only equality flags, times and numeric modes. Data and
     * synchronized publication remain Kotlin; no MAC addresses cross JNI. */
    private fun action(op:Int,address:String,at:Long,mode:Int=-1,enabled:Boolean=true):Int {
        val current=turn.value
        val same=current?.address.equals(address,ignoreCase=true)
        val claimed=current?.claimed==true
        val choiceMatches=chosenFor.equals(address,ignoreCase=true)
        val seen=current?.seen
        val flags=(if(same)1 else 0) or (if(claimed)2 else 0) or (if(choiceMatches)4 else 0) or
            (if(enabled)8 else 0) or (if(seen!=null)16 else 0)
        if(allowNative&&NativeApp.AVAILABLE) {
            val r=try{NativeApp.smartTurnNative(op,flags,seen?:-1,mode,at,current?.until?:0L,chosenAt)}
                catch (_:LinkageError){-1} catch (_:SecurityException){-1}
            val valid=when(op){0->r==1||r==2;1->r==0||r==3||r==4;2->r==0||r==1||r==5;3,4->r==0||r==5;5->r==0||r==1;else->false}
            if(valid)return r
        }
        val open=same&&!claimed&&current!=null&&at<=current.until
        return when(op){
            0->if(choiceMatches&&at-chosenAt in 0..CHOICE_HOLDS_MS)1 else 2
            1->if(!same||claimed)0 else if(seen==null)3 else if(seen!=mode)4 else 0
            2->if(!enabled)1 else if(open)5 else 0
            3->if(open)5 else 0
            4->if(same&&claimed)5 else 0
            5->if(same)1 else 0
            else->0
        }
    }

    @Synchronized
    fun expect(address: String, currentMode: Int? = null) {
        val at=now()
        turn.value=if(action(0,address,at)==1)null else Turn(address,at+VALID_MS,currentMode)
    }

    @Synchronized
    fun personChose(address: String) {
        chosenFor=address
        chosenAt=now()
        if(action(5,address,chosenAt)==1)turn.value=null
    }

    @Synchronized
    fun reported(address: String, mode: Int) {
        when(action(1,address,now(),mode)){
            3->turn.value=turn.value?.copy(seen=mode)
            4->personChose(address)
        }
    }

    @Synchronized
    fun isOpen(address:String):Boolean=action(3,address,now())==5

    @Synchronized
    fun claim(address:String,enabled:()->Boolean={true}):Boolean {
        val allowed=enabled()
        return when(action(2,address,now(),enabled=allowed)){
            1->{turn.value=null;false}
            5->{turn.value=turn.value?.copy(claimed=true);true}
            else->false
        }
    }

    @Synchronized
    fun stillClaimed(address:String):Boolean=action(4,address,now())==5

    @Synchronized
    fun end() { turn.value = null }

    suspend fun awaitEnd() { turn.first { it == null } }

    companion object {
        /** Connecting can take three tries. After that the moment has passed. */
        const val VALID_MS = 60_000L
        const val CHOICE_HOLDS_MS = 30_000L
    }
}

/** The receiver closes only a link it opened itself, and never one the app or a tile is using. */
internal fun mayCloseAfterSmartNoise(openedHere: Boolean, screenOpen: Boolean, tileHolds: Boolean): Boolean =
    openedHere && !screenOpen && !tileHolds
