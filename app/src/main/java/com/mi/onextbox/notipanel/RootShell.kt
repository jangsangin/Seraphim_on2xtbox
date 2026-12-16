package com.mi.onextbox.notipanel

import com.topjohnwu.superuser.Shell

/**
 * 알림 패널의 루트 명령 도우미. 앱 전체가 쓰는 libsu 메인 셸(이미 열려 있는 su 하나)을 같이 써서
 * su 프로세스를 따로 하나 더 띄워두지 않는다. 명령은 비동기로 보내고 결과는 기다리지 않는다.
 */
object RootShell {
    /** 명령 보내고, 끝나면 done 호출 (메인 스레드) */
    fun run(cmd: String, done: () -> Unit = {}) {
        Shell.cmd(cmd).submit { done() }
    }

    /** 미리 띄워두기: 첫 터치 전달 때 su 시작 지연이 없도록 메인 셸을 연다 */
    fun warmUp() = Shell.getShell { }
}
