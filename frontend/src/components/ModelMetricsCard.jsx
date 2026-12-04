import React, { useEffect, useRef } from 'react'
import * as echarts from 'echarts'
import { formatNumber } from '../utils/formatter'
import './ModelMetricsCard.css'

/**
 * 当前异常检测模型的指标（RMSE / 准确率 / 异常类 F1）。
 * 指标全部来自 MySQL model_metrics；没有数据时显示"暂无指标数据"，不填充任何示例值。
 */
const ModelMetricsCard = ({ modelVersion, modelMetrics }) => {
  const rmseRef = useRef(null)
  const accRef = useRef(null)
  const f1Ref = useRef(null)

  useEffect(() => {
    if (!modelMetrics) return
    if (!rmseRef.current || !accRef.current || !f1Ref.current) return

    const gauge = (min, max, formatter) => ({
      backgroundColor: 'transparent',
      series: [{
        type: 'gauge',
        startAngle: 210,
        endAngle: -30,
        radius: '85%',
        center: ['50%', '55%'],
        min,
        max,
        axisLine: {
          lineStyle: {
            width: 12,
            color: [[0.3, '#ff2d55'], [0.7, '#ff6b35'], [1, '#00e5a0']]
          }
        },
        pointer: { width: 4, length: '60%', itemStyle: { color: '#00d4ff' } },
        axisTick: { show: false },
        splitLine: { length: 10, lineStyle: { width: 2, color: '#1a2555' } },
        axisLabel: { distance: 15, color: '#5a6380', fontSize: 10 },
        detail: { offsetCenter: [0, '70%'], fontSize: 18, fontWeight: 700, color: '#00d4ff', formatter },
        title: { show: false },
        data: []
      }]
    })

    const rmseChart = echarts.init(rmseRef.current)
    const accChart = echarts.init(accRef.current)
    const f1Chart = echarts.init(f1Ref.current)

    // RMSE 为 0 表示该指标不适用于分类模型（anomaly 模型只记录 accuracy / f1）
    const rmseChart = echarts.init(rmseRef.current)
    const accChart = echarts.init(accRef.current)
    const f1Chart = echarts.init(f1Ref.current)

    rmseChart.setOption(gauge(0, 1, '{value}'))
    rmseChart.setOption({ series: [{ data: [{ value: formatNumber(Number(modelMetrics.rmse) || 0) }] }] })
    accChart.setOption(gauge(0, 100, '{value}%'))
    accChart.setOption({ series: [{ data: [{ value: formatNumber(modelMetrics.accuracy * 100) }] }] })
    f1Chart.setOption(gauge(0, 1, '{value}'))
    f1Chart.setOption({ series: [{ data: [{ value: formatNumber(modelMetrics.f1Score) }] }] })

    const handleResize = () => {
      rmseChart.resize()
      accChart.resize()
      f1Chart.resize()
    }
    window.addEventListener('resize', handleResize)
    return () => {
      window.removeEventListener('resize', handleResize)
      rmseChart.dispose()
      accChart.dispose()
      f1Chart.dispose()
    }
  }, [modelMetrics])

  return (
    <div className="metrics-content">
      {modelVersion ? (
        <div className="metrics-version">
          <span className="metrics-label">当前模型版本:</span>
          <span className="metrics-value">{modelVersion.version}</span>
        </div>
      ) : <div className="metrics-version">暂无模型版本信息</div>}
      {modelMetrics ? (
        <>
          <div className="metrics-gauges">
            <div className="gauge-item">
              <div ref={rmseRef} className="gauge-chart" />
              <div className="gauge-title">RMSE</div>
            </div>
            <div className="gauge-item">
              <div ref={accRef} className="gauge-chart" />
              <div className="gauge-title">准确率</div>
            </div>
            <div className="gauge-item">
              <div ref={f1Ref} className="gauge-chart" />
              <div className="gauge-title">异常类 F1</div>
            </div>
          </div>
          <div className="metrics-time">
            创建时间: {modelMetrics.createdAt?.replace('T', ' ')}
          </div>
        </>
      ) : (
        <div className="metrics-empty">暂无指标数据</div>
      )}
    </div>
  )
}

export default ModelMetricsCard
