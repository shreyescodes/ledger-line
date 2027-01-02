import {
  Bar,
  BarChart,
  CartesianGrid,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts';

export default function ConsumerChart({
  data,
}: {
  data: { name: string; lag: number }[];
}) {
  return (
    <div className="chart" aria-hidden="true">
      <ResponsiveContainer
        width="100%"
        height="100%"
        initialDimension={{ width: 640, height: 220 }}
      >
        <BarChart data={data}>
          <CartesianGrid
            vertical={false}
            stroke="var(--line)"
            strokeDasharray="4 4"
          />
          <XAxis dataKey="name" axisLine={false} tickLine={false} />
          <YAxis
            axisLine={false}
            tickLine={false}
            allowDecimals={false}
            width={44}
          />
          <Tooltip
            cursor={{ fill: 'var(--tint)' }}
            contentStyle={{
              backgroundColor: 'var(--solid)',
              border: '1px solid var(--edge)',
              borderRadius: '12px',
            }}
          />
          <Bar
            dataKey="lag"
            fill="var(--accent)"
            maxBarSize={56}
            radius={[7, 7, 0, 0]}
            isAnimationActive={false}
          />
        </BarChart>
      </ResponsiveContainer>
    </div>
  );
}
