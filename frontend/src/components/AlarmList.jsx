import React from 'react'
import { formatTimestamp } from '../utils/formatter'
import './AlarmList.css'

const AlarmList = ({ alarms }) => {
  return (
    <div className="alarm-list">
      {alarms.length === 0 ? (
        <div className="alarm-empty">暂无告警</div>
      ) : (
        <ul>
          {alarms.map((alarm, idx) => {
            // 后端已把 Redis 中的 JSON 解析为对象；兼容旧版接口返回字符串的情况
            let alarmObj
            try {
              alarmObj = typeof alarm === 'string' ? JSON.parse(alarm) : alarm
            } catch {
              alarmObj = {}
            }
            const isCEP = alarmObj.source === 'CEP'
            const score = Number(alarmObj.anomalyScore) || 0
            return (
              <li key={alarmObj.deviceId ? `${alarmObj.deviceId}-${alarmObj.timestamp}-${idx}` : idx} className="alarm-item" style={{ animationDelay: `${idx * 0.05}s` }}>
                <span className="alarm-device">{alarmObj.deviceId || 'unknown'}</span>
                <span className={`alarm-source ${isCEP ? 'cep' : 'model'}`}>
                  {isCEP ? `CEP-${alarmObj.ruleId || ''}` : 'MODEL'}
                </span>
                <span className="alarm-score">异常概率 {(score * 100).toFixed(0)}%</span>
                <span className="alarm-time">{formatTimestamp(alarmObj.timestamp)}</span>
              </li>
            )
          })}
        </ul>
      )}
    </div>
  )
}

export default AlarmList

