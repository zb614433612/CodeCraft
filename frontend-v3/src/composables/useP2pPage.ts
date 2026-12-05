import { computed, ref } from 'vue'
import {
  getP2pStatus,
  getP2pAddress,
  getP2pName,
  setP2pName,
  generateQrCode,
  parseQrCode,
  connectPeer,
  disconnectPeer,
  deletePeer,
  reconnectPeer,
  getPeers,
  setRemark,
  grantAgentAuth,
  cancelAgentAuth,
  getMyAuthToPeer,
  getPeerAuthToMe
} from '../api/p2p'
import type { P2pStatus, P2pAddressInfo, P2pSignalingResult } from '../components/P2pSelfDrawer.vue'
import type { P2pPeer } from '../components/P2pPeerRow.vue'
import type { AgentAuthItem } from '../components/P2pPeerDrawer.vue'
import { confirmDelete } from '../utils/confirm'
import { readErrorMessage } from '../utils/api-error'
import { toast } from '../utils/toast'
import { useAgentList } from './useAgentList'

/**
 * 设备互联页的数据与操作（从 App.vue 拆出，2026-12-05，T4 容器化第六批）。
 *
 * <p><b>数据接缝</b>（/api/p2p）：status / address / name / peers / qrcode / connect /
 * disconnect / reconnect / delete / remark / agent-auth（sent、received、grant、cancel）。</p>
 *
 * <p><b>行为不变</b>：status / address / signaling 保持非空默认值（模板大量 status?.xxx
 * 无需改动）；二维码只在打开「我的二维码」抽屉时生成；授权保存用差集
 * （新增 → grant，移除 → cancel）；删除设备连带聊天记录与已接收文件需二次确认。</p>
 */
export function useP2pPage() {
  const { agentList } = useAgentList()

  const selfName = ref('')
  const status = ref<P2pStatus>({
    running: false,
    peerId: '',
    port: 0,
    peerCount: 0,
    certFingerprint: '',
    myName: ''
  })
  const address = ref<P2pAddressInfo>({ addresses: [], bestAddress: null, hasIpv6: false })
  const signaling = ref<P2pSignalingResult>({
    connectionString: '',
    compactString: '',
    qrCodeBase64: ''
  })
  const peers = ref<P2pPeer[]>([])
  const sentAgents = ref<Record<string, AgentAuthItem[]>>({})
  const receivedAgents = ref<Record<string, AgentAuthItem[]>>({})
  const connecting = ref(false)
  /** 二维码解析后回填的连接串 */
  const parsedConnStr = ref('')
  const loading = ref(false)
  const error = ref('')

  /** 可授权的 Agent：后端 body 为 { agentConfigIds: number[] }，这里把 id 统一成 number */
  const availableAgents = computed<AgentAuthItem[]>(() =>
    agentList.value.map(a => ({ id: Number(a.id), name: a.name, avatar: a.avatar }))
  )

  /** 每个节点已授权数量（列表行展示用） */
  const grantedCounts = computed<Record<string, number>>(() => {
    const out: Record<string, number> = {}
    Object.entries(sentAgents.value).forEach(([peerId, list]) => {
      out[peerId] = list.length
    })
    return out
  })

  async function load() {
    loading.value = true
    error.value = ''
    try {
      const [statusRes, addressRes, nameRes, peerList] = await Promise.all([
        getP2pStatus().catch(() => null),
        getP2pAddress().catch(() => null),
        getP2pName().catch(() => null),
        getPeers().catch(() => [] as P2pPeer[])
      ])
      if (statusRes) status.value = statusRes
      if (addressRes) address.value = addressRes
      selfName.value = nameRes?.name || statusRes?.myName || ''
      peers.value = peerList || []

      // 逐个节点拉「我授权给对方」与「对方授权给我」的 Agent（节点数很少，可并行）
      const sent: Record<string, AgentAuthItem[]> = {}
      const received: Record<string, AgentAuthItem[]> = {}
      await Promise.all(
        (peerList || []).map(async peer => {
          const [s, r] = await Promise.all([
            getMyAuthToPeer(peer.peerId).catch(() => [] as AgentAuthItem[]),
            getPeerAuthToMe(peer.peerId).catch(() => [] as AgentAuthItem[])
          ])
          sent[peer.peerId] = s || []
          received[peer.peerId] = r || []
        })
      )
      sentAgents.value = sent
      receivedAgents.value = received
    } catch (err) {
      error.value = readErrorMessage(err, '加载设备互联信息失败')
    } finally {
      loading.value = false
    }
  }

  /** 生成连接二维码（POST /p2p/qrcode） */
  async function loadSignaling() {
    try {
      signaling.value = await generateQrCode()
    } catch (err) {
      toast.error(readErrorMessage(err, '生成连接二维码失败'))
    }
  }

  /** 在线 → 断开；离线 → 重连 */
  async function toggle(peer: P2pPeer) {
    try {
      if (peer.online) await disconnectPeer(peer.peerId)
      else await reconnectPeer(peer.peerId)
      toast.success(peer.online ? '已断开设备' : '已重连设备')
      await load()
    } catch (err) {
      toast.error(readErrorMessage(err, peer.online ? '断开设备失败' : '重连设备失败'))
    }
  }

  async function removePeer(peerId: string) {
    const target = peers.value.find(p => p.peerId === peerId)
    const label = target?.remark || target?.displayName || target?.name
    if (
      !(await confirmDelete('设备', label, {
        hint: '将同时删除聊天记录与已接收文件，此操作不可撤销。'
      }))
    ) {
      return
    }
    try {
      await deletePeer(peerId)
      toast.success('已删除设备')
      await load()
    } catch (err) {
      toast.error(readErrorMessage(err, '删除设备失败'))
    }
  }

  /** 保存备注 + 授权差集（新增 → grant，移除 → cancel） */
  async function savePeer(payload: { peerId: string; remark: string; grantedIds: number[] }) {
    try {
      await setRemark(payload.peerId, payload.remark)
      const before = (sentAgents.value[payload.peerId] || []).map(a => Number(a.id))
      const after = payload.grantedIds.map(Number)
      const toGrant = after.filter(id => !before.includes(id))
      const toCancel = before.filter(id => !after.includes(id))
      if (toGrant.length) await grantAgentAuth(payload.peerId, toGrant)
      if (toCancel.length) await cancelAgentAuth(payload.peerId, toCancel)
      toast.success('已保存设备设置')
      await load()
    } catch (err) {
      toast.error(readErrorMessage(err, '保存设备设置失败'))
    }
  }

  async function connect(connectionString: string) {
    const conn = connectionString.trim()
    if (!conn || connecting.value) return
    connecting.value = true
    try {
      await connectPeer(conn)
      parsedConnStr.value = ''
      toast.success('设备连接成功')
      await load()
    } catch (err) {
      toast.error(readErrorMessage(err, '连接设备失败'))
    } finally {
      connecting.value = false
    }
  }

  /** 二维码解析：后端只要 peerId + fp 两个必填参数（见 ConnectionStringHelper.parse） */
  async function parseQr(imageBase64: string) {
    try {
      const info = await parseQrCode(imageBase64)
      parsedConnStr.value =
        'p2p://' + info.address + '?peerId=' + encodeURIComponent(info.peerId) +
        '&fp=' + encodeURIComponent(info.fingerprint)
      toast.success('二维码解析成功，确认无误后点「连接」')
    } catch (err) {
      toast.error(readErrorMessage(err, '二维码解析失败'))
    }
  }

  async function saveName(name: string) {
    const value = name.trim()
    if (!value) return
    try {
      await setP2pName(value)
      selfName.value = value
      toast.success('已更新本机名称')
      await load()
    } catch (err) {
      toast.error(readErrorMessage(err, '更新本机名称失败'))
    }
  }

  async function refreshQr() {
    await loadSignaling()
  }

  return {
    selfName,
    status,
    address,
    signaling,
    peers,
    sentAgents,
    receivedAgents,
    connecting,
    parsedConnStr,
    loading,
    error,
    availableAgents,
    grantedCounts,
    load,
    loadSignaling,
    toggle,
    removePeer,
    savePeer,
    connect,
    parseQr,
    saveName,
    refreshQr
  }
}
